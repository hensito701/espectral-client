package es.spectral.menu.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.client.Minecraft;

import es.spectral.menu.BridgeAuth;
import es.spectral.menu.BridgeHttp;

/**
 * In-game agent relay (Java 8 HttpURLConnection via {@link BridgeHttp}).
 */
public final class AgentRelay {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int POLL_READ_TIMEOUT_MS = 35_000;
    private static final long BACKOFF_START_MS = 1_000L;
    private static final long BACKOFF_MAX_MS = 30_000L;
    private static final long STATE_INTERVAL_MS = 10_000L;
    private static final long STATE_MIN_GAP_MS = 250L;

    private static AgentRelay instance;
    private static volatile boolean stopping;

    private final String base;
    private final BridgeAuth auth;
    private volatile boolean warnedUnproven;
    private volatile AgentState lastState;
    private volatile long lastStateAt;

    private AgentRelay(String base, String token) {
        this.base = base;
        this.auth = new BridgeAuth(token);
    }

    public static synchronized void start() {
        if (instance != null) return;
        if (!AgentRuntime.enabled()) return;
        String base = AgentRuntime.bridgeUrl();
        String token = AgentRuntime.bridgeToken();
        if (base == null || token == null) {
            LOGGER.warn("agent: relay disabled (missing bridge url or {})", BridgeAuth.TOKEN_ENV);
            return;
        }
        final AgentRelay relay = new AgentRelay(base, token);
        instance = relay;
        stopping = false;
        startThread(new Runnable() {
            @Override
            public void run() { relay.pollLoop(); }
        }, "espectral-agent-relay");
        startThread(new Runnable() {
            @Override
            public void run() { relay.stateLoop(); }
        }, "espectral-agent-state");
        LOGGER.info("agent: relay started ({})", base);
    }

    private static void startThread(Runnable body, String name) {
        Thread thread = new Thread(body, name);
        thread.setDaemon(true);
        thread.start();
    }

    private void pollLoop() {
        long backoff = BACKOFF_START_MS;
        while (!stopping) {
            try {
                if (pollOnce()) {
                    backoff = BACKOFF_START_MS;
                } else {
                    Thread.sleep(backoff);
                    backoff = Math.min(BACKOFF_MAX_MS, backoff * 2);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                LOGGER.debug("agent: poll failed: {}", t.toString());
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                backoff = Math.min(BACKOFF_MAX_MS, backoff * 2);
            }
        }
    }

    private void stateLoop() {
        while (!stopping) {
            try {
                reportStateIfDue();
            } catch (Throwable t) {
                LOGGER.debug("agent: state report failed: {}", t.toString());
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private boolean pollOnce() throws IOException {
        JsonObject reply = post("/agent/poll", new JsonObject(), POLL_READ_TIMEOUT_MS);
        if (reply == null) return false;
        JsonElement policy = reply.get("policy");
        if (policy != null && policy.isJsonObject()) {
            AgentPolicy.apply(policy.getAsJsonObject());
        }
        JsonElement commands = reply.get("commands");
        if (commands != null && commands.isJsonArray()) {
            for (JsonElement element : commands.getAsJsonArray()) {
                if (element.isJsonObject()) handleCommand(element.getAsJsonObject());
            }
        }
        return true;
    }

    private void handleCommand(JsonObject command) {
        String id = string(command, "id");
        String tool = string(command, "tool");
        if (id == null || tool == null) return;
        JsonObject args = new JsonObject();
        JsonElement rawArgs = command.get("args");
        if (rawArgs != null && rawArgs.isJsonObject()) args = rawArgs.getAsJsonObject();
        long timeoutMs = 30_000L;
        JsonElement rawTimeout = command.get("timeout_ms");
        if (rawTimeout != null && rawTimeout.isJsonPrimitive() && rawTimeout.getAsJsonPrimitive().isNumber()) {
            timeoutMs = rawTimeout.getAsLong();
        }
        CompletableFuture<JsonObject> future = AgentTools.dispatch(Minecraft.getInstance(), tool, args, timeoutMs);
        try {
            JsonObject data = AgentTools.await(future, timeoutMs);
            postResult(id, true, data, null, null);
        } catch (AgentException e) {
            postResult(id, false, null, e.code(), e.getMessage());
        } catch (Throwable t) {
            postResult(id, false, null, "FAILED", String.valueOf(t));
        }
    }

    private void postResult(String id, boolean ok, JsonObject data, String errorCode, String errorMessage) {
        JsonObject body = new JsonObject();
        body.addProperty("id", id);
        body.addProperty("ok", ok);
        if (ok && data != null) body.add("data", data);
        if (!ok) {
            JsonObject error = new JsonObject();
            error.addProperty("code", errorCode != null ? errorCode : "FAILED");
            error.addProperty("message", errorMessage != null ? errorMessage : "the tool failed");
            body.add("error", error);
        }
        try {
            post("/agent/result", body, 5_000);
        } catch (Exception e) {
            LOGGER.debug("agent: could not post result {}: {}", id, e.toString());
        }
    }

    private void reportStateIfDue() {
        AgentState state = AgentStatePublisher.current();
        if (state == null) return;
        long now = System.currentTimeMillis();
        boolean changed = !state.sameAs(lastState);
        if (!changed && now - lastStateAt < STATE_INTERVAL_MS) return;
        if (changed && now - lastStateAt < STATE_MIN_GAP_MS) return;
        lastState = state;
        lastStateAt = now;
        try {
            post("/agent/state", state.toJson(), 5_000);
        } catch (Exception e) {
            LOGGER.debug("agent: could not post state: {}", e.toString());
        }
    }

    private JsonObject post(String path, JsonObject body, int readTimeoutMs) throws IOException {
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        BridgeHttp.Response res = BridgeHttp.postSigned(base + path, auth, payload, CONNECT_TIMEOUT_MS, readTimeoutMs);
        if (res == null) {
            if (!warnedUnproven) {
                warnedUnproven = true;
                LOGGER.warn("agent: ignoring an unproven bridge answer");
            }
            return null;
        }
        if (res.status != 200) return null;
        String text = new String(res.body, StandardCharsets.UTF_8);
        if (text.isEmpty()) return null;
        JsonElement parsed = new JsonParser().parse(text);
        return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
    }

    private static String string(JsonObject json, String name) {
        JsonElement el = json.get(name);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                ? el.getAsString() : null;
    }
}
