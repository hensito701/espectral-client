package es.spectral.menu.cosmetics;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import es.spectral.menu.BridgeAuth;
import es.spectral.menu.BridgeHttp;

/** Client for the launcher's {@code POST /api/bridge/cosmetics} route (Java 8 port). */
public final class WardrobeBridge {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final int TIMEOUT_MS = 5000;

    public static final class Item {
        private final String id, requires, es, en;
        public Item(String id, String requires, String es, String en) {
            this.id = id; this.requires = requires; this.es = es; this.en = en;
        }
        public String id() { return id; }
        public String requires() { return requires; }
        public String es() { return es; }
        public String en() { return en; }
    }

    public static final class Slot {
        private final String id;
        private final List<Item> items;
        public Slot(String id, List<Item> items) { this.id = id; this.items = items; }
        public String id() { return id; }
        public List<Item> items() { return items; }
    }

    public static final class Wardrobe {
        private final List<Slot> slots;
        private final Map<String, String> loadout;
        private final boolean share, emotes, mvp;
        private final Set<String> flags;
        public Wardrobe(List<Slot> slots, Map<String, String> loadout, boolean share,
                boolean emotes, boolean mvp, Set<String> flags) {
            this.slots = slots; this.loadout = loadout; this.share = share;
            this.emotes = emotes; this.mvp = mvp; this.flags = flags;
        }
        public List<Slot> slots() { return slots; }
        public Map<String, String> loadout() { return loadout; }
        public boolean share() { return share; }
        public boolean emotes() { return emotes; }
        public boolean mvp() { return mvp; }
        public Set<String> flags() { return flags; }
    }

    private static final class Op {
        final JsonObject patch;
        Op(JsonObject patch) { this.patch = patch; }
    }

    private static volatile Wardrobe wardrobe;
    private static volatile int serial;
    private static volatile String errorKey;
    private static volatile String errorCode;
    private static volatile boolean reachable;
    private static final AtomicInteger INFLIGHT = new AtomicInteger();
    private static final LinkedBlockingQueue<Op> QUEUE = new LinkedBlockingQueue<>();
    private static volatile boolean started;

    private WardrobeBridge() {}

    public static boolean configured() {
        String url = System.getProperty("espectral.bridge.url");
        return url != null && !url.isEmpty() && BridgeAuth.tokenFromEnv() != null;
    }

    public static Wardrobe wardrobe() { return wardrobe; }
    public static int serial() { return serial; }
    public static boolean busy() { return INFLIGHT.get() > 0; }
    public static boolean reachable() { return reachable; }
    public static String errorKey() { return errorKey; }
    public static String errorCode() { return errorCode; }

    public static void requestLoad() {
        submit(new Op(null));
    }

    public static void requestPatch(JsonObject patch) {
        if (patch == null || patch.entrySet().isEmpty()) return;
        JsonObject copy = new JsonParser().parse(patch.toString()).getAsJsonObject();
        submit(new Op(copy));
    }

    private static void submit(Op op) {
        if (!configured()) {
            markUnreachable();
            return;
        }
        ensureStarted();
        INFLIGHT.incrementAndGet();
        if (!QUEUE.offer(op)) {
            INFLIGHT.decrementAndGet();
            markUnreachable();
        }
    }

    private static synchronized void ensureStarted() {
        if (started) return;
        started = true;
        Thread worker = new Thread(WardrobeBridge::loop, "espectral-wardrobe");
        worker.setDaemon(true);
        worker.start();
    }

    private static void loop() {
        String base = System.getProperty("espectral.bridge.url");
        String token = BridgeAuth.tokenFromEnv();
        if (base == null || base.isEmpty() || token == null) {
            markUnreachable();
            return;
        }
        BridgeAuth auth = new BridgeAuth(token);
        while (true) {
            Op op;
            try {
                op = QUEUE.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                exchange(base, auth, op);
            } catch (Exception e) {
                LOGGER.debug("wardrobe bridge exchange failed: {}", e.toString());
                markUnreachable();
            } finally {
                INFLIGHT.decrementAndGet();
                serial++;
            }
        }
    }

    private static void exchange(String base, BridgeAuth auth, Op op) throws Exception {
        JsonObject body = new JsonObject();
        if (op.patch != null) body.add("patch", op.patch);
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        BridgeHttp.Response resp = BridgeHttp.postSigned(base + "/cosmetics", auth, bytes, TIMEOUT_MS, TIMEOUT_MS);
        if (resp == null) {
            markUnreachable();
            return;
        }
        String text = new String(resp.body, StandardCharsets.UTF_8);
        reachable = true;
        if (resp.status == 200) {
            applyView(text);
            return;
        }
        String code = errorCodeOf(text);
        if ("BRIDGE_AUTH".equals(code) || "BRIDGE_OUTDATED".equals(code)) {
            markUnreachable();
            return;
        }
        errorCode = code;
        errorKey = errorKeyOf(code);
    }

    private static void applyView(String text) {
        try {
            JsonObject root = new JsonParser().parse(text).getAsJsonObject();
            List<Slot> slots = new ArrayList<>();
            JsonElement slotsEl = root.get("slots");
            if (slotsEl != null && slotsEl.isJsonArray()) {
                for (JsonElement el : slotsEl.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    JsonObject s = el.getAsJsonObject();
                    String id = str(s, "slot");
                    if (id == null) continue;
                    List<Item> items = new ArrayList<>();
                    JsonElement itemsEl = s.get("items");
                    if (itemsEl != null && itemsEl.isJsonArray()) {
                        for (JsonElement ie : itemsEl.getAsJsonArray()) {
                            if (!ie.isJsonObject()) continue;
                            JsonObject io = ie.getAsJsonObject();
                            String itemId = str(io, "id");
                            if (itemId == null) continue;
                            Map<String, String> names = new LinkedHashMap<>();
                            JsonElement nameEl = io.get("name");
                            if (nameEl != null && nameEl.isJsonObject()) {
                                for (Map.Entry<String, JsonElement> n : nameEl.getAsJsonObject().entrySet()) {
                                    if (n.getValue().isJsonPrimitive()) {
                                        names.put(n.getKey(), n.getValue().getAsString());
                                    }
                                }
                            }
                            items.add(new Item(itemId, str(io, "requires"), names.get("es"), names.get("en")));
                        }
                    }
                    slots.add(new Slot(id, Collections.unmodifiableList(items)));
                }
            }
            Map<String, String> loadout = new LinkedHashMap<>();
            JsonElement loadoutEl = root.get("loadout");
            if (loadoutEl != null && loadoutEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : loadoutEl.getAsJsonObject().entrySet()) {
                    JsonElement v = e.getValue();
                    if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()
                            && !v.getAsString().isEmpty()) {
                        loadout.put(e.getKey(), v.getAsString());
                    }
                }
            }
            Set<String> flags = new LinkedHashSet<>();
            JsonElement flagsEl = root.get("flags");
            if (flagsEl != null && flagsEl.isJsonArray()) {
                for (JsonElement f : flagsEl.getAsJsonArray()) {
                    if (f.isJsonPrimitive()) flags.add(f.getAsString());
                }
            }
            boolean mvp = bool(root, "mvp");
            wardrobe = new Wardrobe(Collections.unmodifiableList(slots), Collections.unmodifiableMap(loadout),
                    bool(root, "share"), bool(root, "emotes"), mvp, Collections.unmodifiableSet(flags));
            errorKey = null;
            errorCode = null;
            reachable = true;
        } catch (Exception e) {
            LOGGER.debug("wardrobe view parse failed: {}", e.getMessage());
            markUnreachable();
        }
    }

    private static void markUnreachable() {
        reachable = false;
        errorCode = null;
        errorKey = null;
    }

    public static String errorKeyOf(String code) {
        if (code == null) return "espectral.cosmetics.err.generic";
        switch (code) {
            case "FLAG_REQUIRED": return "espectral.cosmetics.err.mvp";
            case "EXCLUSIVE_CONFLICT": return "espectral.cosmetics.err.exclusive";
            case "UNKNOWN_COSMETIC":
            case "WRONG_SLOT":
            case "BAD_LOADOUT":
            case "BAD_PATCH":
                return "espectral.cosmetics.err.invalid";
            case "BRIDGE_NO_ACCOUNT": return "espectral.cosmetics.err.noaccount";
            default: return "espectral.cosmetics.err.generic";
        }
    }

    private static String errorCodeOf(String text) {
        try {
            JsonObject root = new JsonParser().parse(text).getAsJsonObject();
            JsonElement err = root.get("error");
            if (err != null && err.isJsonObject()) {
                return str(err.getAsJsonObject(), "code");
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String str(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                ? el.getAsString() : null;
    }

    private static boolean bool(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()
                && el.getAsBoolean();
    }
}
