package es.spectral.menu.localserver;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import es.spectral.menu.BridgeAuth;

/**
 * Signed loopback HTTP client for the launcher's {@code /api/bridge/local-server/*}
 * routes (engine {@code loopback.rs} + {@code local_server/mod.rs}).
 *
 * <p>All network I/O runs on a single daemon worker thread; the Minecraft client
 * thread only reads volatile snapshots or submits async callbacks.
 */
public final class LocalServerBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger("espectral-client");
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(20);

    public record BackendInfo(
            String id,
            String name,
            String license,
            boolean compatible,
            String reason,
            String installedVersion,
            String latestVersion,
            String latestMcVersion,
            boolean updateAvailable,
            boolean needsExtract,
            boolean usingCustomBinary) {}

    public record Status(
            String mcVersion,
            boolean eulaAccepted,
            String defaultEngine,
            String updatePolicy,
            boolean autoBackup,
            Map<String, String> worldEngines,
            List<BackendInfo> backends) {

        public BackendInfo findBackend(String id) {
            if (id == null) return null;
            for (BackendInfo b : backends) {
                if (id.equalsIgnoreCase(b.id())) {
                    return b;
                }
            }
            return null;
        }
    }

    public record StartResult(String jobId, String errorCode, String errorMessage) {
        public boolean ok() {
            return jobId != null && !jobId.isEmpty() && errorCode == null;
        }
    }

    public record JobView(
            String jobId,
            String state,
            Integer progressPct,
            String message,
            String backend,
            String version,
            Integer port,
            String worldId,
            List<String> serverModsWarning,
            String error,
            String errorCode) {}

    private record Task(String path, JsonObject body, Duration timeout, Consumer<Response> handler) {}

    private record Response(boolean transportOk, int status, String body) {}

    private static volatile Status cachedStatus;
    private static volatile boolean reachable;
    private static volatile int serial;

    private static final LinkedBlockingQueue<Task> QUEUE = new LinkedBlockingQueue<>();
    private static volatile boolean started;

    private LocalServerBridge() {}

    public static boolean configured() {
        String url = System.getProperty("espectral.bridge.url");
        return url != null && !url.isEmpty() && BridgeAuth.tokenFromEnv() != null;
    }

    public static Status status() {
        return cachedStatus;
    }

    public static boolean reachable() {
        return reachable;
    }

    public static int serial() {
        return serial;
    }

    public static void requestStatus(String mcVersion, boolean checkUpdates) {
        JsonObject body = new JsonObject();
        if (mcVersion != null && !mcVersion.isEmpty()) {
            body.addProperty("mc_version", mcVersion);
        }
        body.addProperty("check_updates", checkUpdates);
        submit("/local-server/status", body, HTTP_TIMEOUT, resp -> {
            if (resp.transportOk() && resp.status() == 200) {
                Status parsed = parseStatus(resp.body());
                if (parsed != null) {
                    cachedStatus = parsed;
                    reachable = true;
                    LocalServerSession.applyInitialDefault(parsed.defaultEngine());
                } else {
                    reachable = false;
                }
            } else if (!resp.transportOk()) {
                reachable = false;
            }
            serial++;
        });
    }

    public static void startAsync(
            String backend,
            String worldId,
            String mcVersion,
            String playerName,
            String playerUuid,
            boolean onlineMode,
            int renderDistance,
            int simulationDistance,
            boolean acceptEula,
            Consumer<StartResult> callback) {
        JsonObject body = new JsonObject();
        body.addProperty("backend", backend);
        body.addProperty("world_id", worldId);
        if (mcVersion != null && !mcVersion.isEmpty()) body.addProperty("mc_version", mcVersion);
        if (playerName != null && !playerName.isEmpty()) body.addProperty("player_name", playerName);
        if (playerUuid != null && !playerUuid.isEmpty()) body.addProperty("player_uuid", playerUuid);
        body.addProperty("online_mode", onlineMode);
        body.addProperty("render_distance", renderDistance);
        body.addProperty("simulation_distance", simulationDistance);
        body.addProperty("accept_eula", acceptEula);

        submit("/local-server/start", body, HTTP_TIMEOUT, resp -> {
            if (!resp.transportOk()) {
                reachable = false;
                serial++;
                callback.accept(new StartResult(null, "LAUNCHER_OFFLINE",
                        "Could not reach Espectral Client launcher."));
                return;
            }
            reachable = true;
            if (resp.status() == 200) {
                try {
                    JsonObject obj = JsonParser.parseString(resp.body()).getAsJsonObject();
                    String jobId = str(obj, "job_id");
                    if (acceptEula && cachedStatus != null && !cachedStatus.eulaAccepted()) {
                        cachedStatus = new Status(
                                cachedStatus.mcVersion(),
                                true,
                                cachedStatus.defaultEngine(),
                                cachedStatus.updatePolicy(),
                                cachedStatus.autoBackup(),
                                cachedStatus.worldEngines(),
                                cachedStatus.backends());
                    }
                    callback.accept(new StartResult(jobId, null, null));
                    return;
                } catch (Exception e) {
                    callback.accept(new StartResult(null, "BAD_RESPONSE", e.getMessage()));
                    return;
                }
            }
            String[] err = parseError(resp.body());
            callback.accept(new StartResult(null, err[0], err[1]));
        });
    }

    public static void pollAsync(String jobId, Consumer<JobView> callback) {
        JsonObject body = new JsonObject();
        body.addProperty("job_id", jobId);
        submit("/local-server/poll", body, HTTP_TIMEOUT, resp -> {
            if (!resp.transportOk()) {
                reachable = false;
                callback.accept(new JobView(jobId, "failed", null,
                        "Lost connection to Espectral Client launcher.",
                        null, null, null, null, List.of(),
                        "Lost connection to Espectral Client launcher.", "LAUNCHER_OFFLINE"));
                return;
            }
            if (resp.status() == 200) {
                JobView view = parseJob(resp.body());
                if (view != null) {
                    callback.accept(view);
                    return;
                }
            }
            String[] err = parseError(resp.body());
            callback.accept(new JobView(jobId, "failed", null, err[1],
                    null, null, null, null, List.of(), err[1], err[0]));
        });
    }

    public static void cancelAsync(String jobId) {
        if (jobId == null || jobId.isEmpty()) return;
        JsonObject body = new JsonObject();
        body.addProperty("job_id", jobId);
        submit("/local-server/cancel", body, HTTP_TIMEOUT, resp -> {});
    }

    public static void setPausedAsync(boolean paused) {
        JsonObject body = new JsonObject();
        body.addProperty("paused", paused);
        submit("/local-server/pause", body, HTTP_TIMEOUT, resp -> {});
    }

    public static void stopAsync() {
        submit("/local-server/stop", new JsonObject(), STOP_TIMEOUT, resp -> {});
    }

    private static void submit(String path, JsonObject body, Duration timeout, Consumer<Response> handler) {
        if (!configured()) {
            reachable = false;
            serial++;
            handler.accept(new Response(false, 0, ""));
            return;
        }
        ensureStarted();
        if (!QUEUE.offer(new Task(path, body, timeout, handler))) {
            handler.accept(new Response(false, 0, ""));
        }
    }

    private static synchronized void ensureStarted() {
        if (started) return;
        started = true;
        Thread worker = new Thread(LocalServerBridge::loop, "espectral-local-server");
        worker.setDaemon(true);
        worker.start();
    }

    private static void loop() {
        HttpClient http;
        try {
            http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
        } catch (Exception e) {
            LOGGER.warn("LocalServerBridge HTTP client unavailable: {}", e.getMessage());
            reachable = false;
            return;
        }
        String base = System.getProperty("espectral.bridge.url");
        String token = BridgeAuth.tokenFromEnv();
        if (base == null || base.isEmpty() || token == null) {
            reachable = false;
            return;
        }
        BridgeAuth auth = new BridgeAuth(token);
        while (true) {
            Task task;
            try {
                task = QUEUE.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            Response response;
            try {
                response = sendSigned(http, base, auth, task);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                LOGGER.debug("local-server bridge {} failed: {}", task.path(), e.toString());
                response = new Response(false, 0, "");
            }
            try {
                task.handler().accept(response);
            } catch (Throwable t) {
                LOGGER.warn("local-server bridge handler error: {}", t.toString());
            }
        }
    }

    private static Response sendSigned(HttpClient http, String base, BridgeAuth auth, Task task) throws Exception {
        byte[] bytes = task.body().toString().getBytes(StandardCharsets.UTF_8);
        URI uri = URI.create(base + task.path());
        String nonce = BridgeAuth.newNonce();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(task.timeout())
                .header("content-type", "application/json")
                .header("x-espectral-client", "1")
                .header(BridgeAuth.ID_HEADER, auth.id())
                .header(BridgeAuth.NONCE_HEADER, nonce)
                .header(BridgeAuth.MAC_HEADER,
                        auth.requestMac("POST", BridgeAuth.target(uri), nonce, bytes))
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build();
        HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        String proof = resp.headers().firstValue(BridgeAuth.PROOF_HEADER).orElse(null);
        if (!auth.proofOk(nonce, resp.body(), proof)) {
            return new Response(false, 0, "");
        }
        return new Response(true, resp.statusCode(), new String(resp.body(), StandardCharsets.UTF_8));
    }

    private static Status parseStatus(String text) {
        try {
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            Map<String, String> worldEngines = new LinkedHashMap<>();
            JsonElement weEl = root.get("world_engines");
            if (weEl != null && weEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : weEl.getAsJsonObject().entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        worldEngines.put(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
            List<BackendInfo> backends = new ArrayList<>();
            JsonElement bEl = root.get("backends");
            if (bEl != null && bEl.isJsonArray()) {
                for (JsonElement el : bEl.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    JsonObject bo = el.getAsJsonObject();
                    backends.add(new BackendInfo(
                            str(bo, "id"),
                            str(bo, "name"),
                            str(bo, "license"),
                            bool(bo, "compatible"),
                            str(bo, "reason"),
                            str(bo, "installed_version"),
                            str(bo, "latest_version"),
                            str(bo, "latest_mc_version"),
                            bool(bo, "update_available"),
                            bool(bo, "needs_extract"),
                            bool(bo, "using_custom_binary")));
                }
            }
            return new Status(
                    str(root, "mc_version"),
                    bool(root, "eula_accepted"),
                    nonNull(str(root, "default_engine"), "vanilla"),
                    nonNull(str(root, "update_policy"), "notify"),
                    bool(root, "auto_backup"),
                    Collections.unmodifiableMap(worldEngines),
                    List.copyOf(backends));
        } catch (Exception e) {
            LOGGER.debug("failed to parse local-server status: {}", e.getMessage());
            return null;
        }
    }

    private static JobView parseJob(String text) {
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            List<String> mods = new ArrayList<>();
            JsonElement wEl = o.get("server_mods_warning");
            if (wEl != null && wEl.isJsonArray()) {
                for (JsonElement m : wEl.getAsJsonArray()) {
                    if (m.isJsonPrimitive()) mods.add(m.getAsString());
                }
            }
            return new JobView(
                    str(o, "job_id"),
                    nonNull(str(o, "state"), "starting"),
                    integer(o, "progress_pct"),
                    nonNull(str(o, "message"), ""),
                    str(o, "backend"),
                    str(o, "version"),
                    integer(o, "port"),
                    str(o, "world_id"),
                    List.copyOf(mods),
                    str(o, "error"),
                    str(o, "error_code"));
        } catch (Exception e) {
            return null;
        }
    }

    private static String[] parseError(String text) {
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            JsonElement err = o.get("error");
            if (err != null && err.isJsonObject()) {
                JsonObject eo = err.getAsJsonObject();
                return new String[] {
                        nonNull(str(eo, "code"), "ERROR"),
                        nonNull(str(eo, "message"), "Local server request failed.")
                };
            }
        } catch (Exception ignored) {}
        return new String[] { "ERROR", "Local server request failed." };
    }

    private static String str(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString() : null;
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() && el.getAsBoolean();
    }

    private static Integer integer(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber() ? el.getAsInt() : null;
    }

    private static String nonNull(String v, String fallback) {
        return v == null || v.isEmpty() ? fallback : v;
    }
}
