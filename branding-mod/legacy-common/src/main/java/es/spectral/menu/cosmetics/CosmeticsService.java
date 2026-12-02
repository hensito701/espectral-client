package es.spectral.menu.cosmetics;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

import es.spectral.menu.BridgeAuth;
import es.spectral.menu.BridgeHttp;

/** Background owner of cosmetics state and loopback bridge presence (Java 8 port). */
public final class CosmeticsService {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final int MAX_PEERS = 256;
    private static final long TICK_MS = 2000L;
    private static final int HTTP_TIMEOUT_MS = 2000;

    public static final class Own {
        private final UUID uuid;
        private final GrantVerifier.Grant grant;
        private final String grantJws;
        private final boolean share;
        private final Loadout loadout;
        private final boolean emotes;

        static final Own EMPTY = new Own(null, null, null, false, Loadout.EMPTY, false);

        public Own(UUID uuid, GrantVerifier.Grant grant, String grantJws, boolean share,
                Loadout loadout, boolean emotes) {
            this.uuid = uuid;
            this.grant = grant;
            this.grantJws = grantJws;
            this.share = share;
            this.loadout = loadout;
            this.emotes = emotes;
        }

        public UUID uuid() { return uuid; }
        public GrantVerifier.Grant grant() { return grant; }
        public String grantJws() { return grantJws; }
        public boolean share() { return share; }
        public Loadout loadout() { return loadout; }
        public boolean emotes() { return emotes; }
    }

    private static final class Peer {
        final boolean present;
        final GrantVerifier.Grant grant;
        final Loadout loadout;

        Peer(boolean present, GrantVerifier.Grant grant, Loadout loadout) {
            this.present = present;
            this.grant = grant;
            this.loadout = loadout;
        }
    }

    private static volatile Own own = Own.EMPTY;
    private static final Map<String, Peer> PEERS =
            Collections.synchronizedMap(new LinkedHashMap<String, Peer>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Peer> eldest) {
                    return size() > MAX_PEERS;
                }
            });
    private static volatile Set<UUID> pending = Collections.emptySet();
    private static Thread worker;
    private static volatile boolean workerStarted;

    private CosmeticsService() {}

    public static void ensureStarted() { ensureWorker(); }
    public static Own own() { return own; }

    public static GrantVerifier.Grant peerGrant(UUID uuid) {
        if (uuid == null) return null;
        Peer p = PEERS.get(GrantVerifier.subject(uuid));
        return p != null ? p.grant : null;
    }

    public static Loadout peerLoadout(UUID uuid) {
        if (uuid == null) return null;
        Peer p = PEERS.get(GrantVerifier.subject(uuid));
        return p != null ? p.loadout : null;
    }

    public static boolean peerPresent(UUID uuid) {
        if (uuid == null) return false;
        Peer p = PEERS.get(GrantVerifier.subject(uuid));
        return p != null && p.present;
    }

    public static void onClientTick(Minecraft minecraft) {
        ensureWorker();
        boolean connected = minecraft != null && minecraft.getConnection() != null
                && minecraft.player != null && !minecraft.hasSingleplayerServer();
        if (!connected) {
            if (!pending.isEmpty()) pending = Collections.emptySet();
            if (!PEERS.isEmpty()) PEERS.clear();
            return;
        }
        try {
            Collection<net.minecraft.client.multiplayer.PlayerInfo> players = minecraft.getConnection().getOnlinePlayers();
            if (players == null || players.isEmpty()) {
                pending = Collections.emptySet();
            } else {
                Set<UUID> ids = new HashSet<>(players.size());
                for (net.minecraft.client.multiplayer.PlayerInfo info : players) {
                    if (info != null && info.getProfile() != null && info.getProfile().getId() != null) {
                        ids.add(info.getProfile().getId());
                    }
                }
                pending = Collections.unmodifiableSet(ids);
            }
        } catch (Exception ignored) {
        }
    }

    private static void ensureWorker() {
        if (workerStarted) return;
        synchronized (CosmeticsService.class) {
            if (workerStarted) return;
            workerStarted = true;
            worker = new Thread(CosmeticsService::loop, "espectral-cosmetics");
            worker.setDaemon(true);
            worker.start();
        }
    }

    private static void loop() {
        String bridgeUrl = System.getProperty("espectral.bridge.url");
        String bridgeToken = BridgeAuth.tokenFromEnv();
        BridgeAuth auth = (bridgeUrl != null && !bridgeUrl.isEmpty() && bridgeToken != null)
                ? new BridgeAuth(bridgeToken) : null;
        Path statePath = FabricLoader.getInstance().getConfigDir().resolve("espectral-cosmetics.json");
        long knownMtime = -1L;
        while (true) {
            try {
                knownMtime = pollState(statePath, knownMtime);
                if (auth != null) {
                    pollBridge(bridgeUrl, auth);
                }
            } catch (Throwable t) {
                LOGGER.debug("cosmetics service tick failed: {}", t.toString());
            }
            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }

    private static long pollState(Path path, long knownMtime) {
        try {
            if (!Files.exists(path)) {
                if (own != Own.EMPTY) own = Own.EMPTY;
                return -1L;
            }
            long mtime = Files.getLastModifiedTime(path).toMillis();
            if (mtime == knownMtime) return knownMtime;
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            own = parseOwn(content);
            return mtime;
        } catch (Exception e) {
            LOGGER.debug("cosmetics state read failed: {}", e.getMessage());
            return knownMtime;
        }
    }

    private static Own parseOwn(String content) {
        try {
            JsonObject root = new JsonParser().parse(content).getAsJsonObject();
            UUID uuid = null;
            if (root.has("uuid") && root.get("uuid").isJsonPrimitive()) {
                uuid = uuidFromHex(root.get("uuid").getAsString());
            }
            GrantVerifier.Grant grant = null;
            String grantJws = null;
            if (uuid != null && root.has("grant") && root.get("grant").isJsonPrimitive()) {
                String raw = root.get("grant").getAsString();
                grant = GrantVerifier.verify(raw, uuid);
                if (grant != null) grantJws = raw;
            }
            boolean share = root.has("share") && root.get("share").isJsonPrimitive()
                    && root.get("share").getAsBoolean();
            Map<String, String> bySlot = new LinkedHashMap<>(5);
            if (root.has("loadout") && root.get("loadout").isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("loadout").entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        bySlot.put(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
            Set<String> flags = grant != null ? grant.flags() : Collections.emptySet();
            Loadout loadout = Catalog.get().filter(Catalog.get().fromMap(bySlot), flags);
            boolean emotes = !root.has("emotes")
                    || (root.get("emotes").isJsonPrimitive() && root.get("emotes").getAsBoolean());
            return new Own(uuid, grant, grantJws, share, loadout, emotes);
        } catch (Exception e) {
            LOGGER.debug("cosmetics state parse failed: {}", e.getMessage());
            return Own.EMPTY;
        }
    }

    private static void pollBridge(String bridgeUrl, BridgeAuth auth) {
        Set<UUID> ids = pending;
        if (ids.isEmpty()) return;
        StringBuilder body = new StringBuilder(ids.size() * 40 + 16);
        body.append("{\"uuids\":[");
        boolean first = true;
        Set<String> subjects = new LinkedHashSet<>(ids.size());
        for (UUID id : ids) {
            if (id == null) continue;
            String s = GrantVerifier.subject(id);
            if (!subjects.add(s)) continue;
            if (!first) body.append(',');
            body.append('"').append(s).append('"');
            first = false;
        }
        body.append("]}");
        try {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            BridgeHttp.Response resp = BridgeHttp.postSigned(bridgeUrl + "/visible", auth, bytes, HTTP_TIMEOUT_MS, HTTP_TIMEOUT_MS);
            if (resp == null || resp.status != 200) return;
            applyBridgeResponse(subjects, new String(resp.body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            LOGGER.debug("bridge poll failed: {}", e.getMessage());
        }
    }

    private static void applyBridgeResponse(Set<String> requested, String body) {
        JsonObject root;
        try {
            root = new JsonParser().parse(body).getAsJsonObject();
        } catch (Exception e) {
            return;
        }
        Set<String> answered = new HashSet<>();
        JsonElement playersEl = root.get("players");
        if (playersEl != null && playersEl.isJsonArray()) {
            for (JsonElement el : playersEl.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                JsonObject p = el.getAsJsonObject();
                UUID uuid = uuidFromHex(strOrNull(p, "uuid"));
                if (uuid == null) continue;
                String subject = GrantVerifier.subject(uuid);
                answered.add(subject);
                GrantVerifier.Grant grant = null;
                JsonElement grantEl = p.get("grant");
                if (grantEl != null && grantEl.isJsonPrimitive()) {
                    grant = GrantVerifier.verify(grantEl.getAsString(), subject,
                            GrantVerifier.pinnedKey(), System.currentTimeMillis() / 1000L);
                }
                Set<String> flags = grant != null ? grant.flags() : Collections.emptySet();
                Map<String, String> bySlot = new LinkedHashMap<>(5);
                if (p.has("loadout") && p.get("loadout").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : p.getAsJsonObject("loadout").entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            bySlot.put(e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
                Loadout loadout = Catalog.get().filter(Catalog.get().fromMap(bySlot), flags);
                PEERS.put(subject, new Peer(true, grant, loadout));
            }
        }
        for (String subject : requested) {
            if (!answered.contains(subject)) {
                PEERS.remove(subject);
            }
        }
    }

    private static String strOrNull(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                ? el.getAsString() : null;
    }

    private static UUID uuidFromHex(String s) {
        if (s == null) return null;
        try {
            if (s.length() == 36) return UUID.fromString(s);
            if (s.length() == 32) {
                return UUID.fromString(s.substring(0, 8) + "-" + s.substring(8, 12) + "-"
                        + s.substring(12, 16) + "-" + s.substring(16, 20) + "-" + s.substring(20));
            }
        } catch (IllegalArgumentException ignored) {
        }
        return null;
    }
}
