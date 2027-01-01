package es.spectral.menu;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Versioned config store for &lt;instanceDir&gt;/config/espectral-client.json (schema 2).
 * Java 8 port of {@code branding-mod/src/main/java/es/spectral/menu/ClientConfig.java}.
 */
public final class ClientConfig {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ClientConfig INSTANCE = new ClientConfig();

    public static final int SCHEMA_VERSION = 2;

    public static ClientConfig getInstance() { return INSTANCE; }
    public static int schemaVersion() { return SCHEMA_VERSION; }

    public static final class FeatureConfig {
        public boolean enabled;
        public final JsonObject rawObject;

        public FeatureConfig(boolean enabled, JsonObject rawObject) {
            this.enabled = enabled;
            this.rawObject = rawObject != null ? rawObject : new JsonObject();
            this.rawObject.addProperty("enabled", enabled);
        }
    }

    public static final class MacroAction {
        public final String type;
        public final String text;

        public MacroAction(String type, String text) {
            this.type = type != null ? type : "chat";
            this.text = text != null ? text : "";
        }
    }

    public static final class MacroConfig {
        public final String id;
        public final String name;
        public final String keybind;
        public final List<MacroAction> actions;
        public final JsonObject rawObject;

        public MacroConfig(String id, String name, String keybind, List<MacroAction> actions, JsonObject rawObject) {
            this.id = id != null ? id : "";
            this.name = name != null ? name : "";
            this.keybind = keybind != null ? keybind : "";
            this.actions = actions != null ? actions : Collections.emptyList();
            this.rawObject = rawObject != null ? rawObject : new JsonObject();
        }
    }

    public static final String COSMETICS_OWN = "own";
    public static final String COSMETICS_OTHERS = "others";
    public static final String COSMETICS_EMOTES = "emotes";
    public static final String COSMETICS_PHYSICS = "physics";

    public static String cosmeticsSlotKey(String slot) {
        return "slot_" + slot;
    }

    public static final class CosmeticsState {
        public static final int BIT_ESPALDA = 1;
        public static final int BIT_CUELLO = 1 << 1;
        public static final int BIT_CABEZA = 1 << 2;
        public static final int BIT_ELITROS = 1 << 4;
        public static final int ALL_SLOTS = BIT_ESPALDA | BIT_CUELLO | BIT_CABEZA | BIT_ELITROS;

        public final boolean own;
        public final boolean others;
        public final boolean emotes;
        public final boolean physics;
        public final int slotMask;

        public CosmeticsState(boolean own, boolean others, boolean emotes, boolean physics, int slotMask) {
            this.own = own;
            this.others = others;
            this.emotes = emotes;
            this.physics = physics;
            this.slotMask = slotMask & ALL_SLOTS;
        }

        public static final CosmeticsState DEFAULTS =
                new CosmeticsState(true, true, true, true, ALL_SLOTS);

        public boolean slotVisible(String slot) {
            int bit = bitOf(slot);
            return bit != 0 && (slotMask & bit) != 0;
        }

        public static int bitOf(String slot) {
            if (slot == null) return 0;
            switch (slot) {
                case "espalda": return BIT_ESPALDA;
                case "cuello": return BIT_CUELLO;
                case "cabeza": return BIT_CABEZA;
                case "elitros": return BIT_ELITROS;
                default: return 0;
            }
        }
    }

    public static boolean isCosmeticsStateKey(String key) {
        if (key == null) return false;
        return COSMETICS_OWN.equals(key) || COSMETICS_OTHERS.equals(key)
                || COSMETICS_EMOTES.equals(key) || COSMETICS_PHYSICS.equals(key)
                || (key.startsWith("slot_") && CosmeticsState.bitOf(key.substring(5)) != 0);
    }

    private int schema = SCHEMA_VERSION;
    private boolean suiteEnabled = true;
    private volatile CosmeticsState cosmeticsState = CosmeticsState.DEFAULTS;
    private final Map<String, FeatureConfig> features = new HashMap<>();
    private final List<MacroConfig> macros = new ArrayList<>();
    private JsonObject rawRoot = new JsonObject();
    private long lastKnownModified = -1L;

    private ClientConfig() {
        initDefaults();
    }

    private void initDefaults() {
        features.clear();
        for (FeatureRegistry.Feature f : FeatureRegistry.all()) {
            features.put(f.id(), new FeatureConfig(f.defaultEnabled(), null));
        }
    }

    public static Path getConfigPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("espectral-client.json");
    }

    public synchronized void load() {
        Path path = getConfigPath();
        if (!Files.exists(path)) {
            LOGGER.info("Config file {} not found; using defaults", path);
            save();
            return;
        }
        try {
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            JsonElement rootElem = new JsonParser().parse(content);
            if (rootElem != null && rootElem.isJsonObject()) {
                JsonObject rootObj = rootElem.getAsJsonObject();
                int parsedSchema = schema;
                if (rootObj.has("schema") && rootObj.get("schema").isJsonPrimitive()) {
                    parsedSchema = rootObj.get("schema").getAsInt();
                }
                boolean parsedSuite = true;
                if (rootObj.has("suite") && rootObj.get("suite").isJsonObject()) {
                    JsonObject suiteObj = rootObj.getAsJsonObject("suite");
                    if (suiteObj.has("enabled") && suiteObj.get("enabled").isJsonPrimitive()
                            && suiteObj.get("enabled").getAsJsonPrimitive().isBoolean()) {
                        parsedSuite = suiteObj.get("enabled").getAsBoolean();
                    }
                }
                Map<String, FeatureConfig> parsedFeatures = new HashMap<>();
                initDefaults();
                parsedFeatures.putAll(this.features);

                if (rootObj.has("features") && rootObj.get("features").isJsonObject()) {
                    JsonObject featObj = rootObj.getAsJsonObject("features");
                    for (Map.Entry<String, JsonElement> entry : featObj.entrySet()) {
                        String id = entry.getKey();
                        JsonElement val = entry.getValue();
                        if (val.isJsonObject()) {
                            JsonObject obj = val.getAsJsonObject();
                            boolean en = obj.has("enabled") && obj.get("enabled").isJsonPrimitive()
                                    && obj.get("enabled").getAsJsonPrimitive().isBoolean()
                                    && obj.get("enabled").getAsBoolean();
                            parsedFeatures.put(id, new FeatureConfig(en, obj));
                        } else if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isBoolean()) {
                            boolean en = val.getAsBoolean();
                            JsonObject obj = new JsonObject();
                            obj.addProperty("enabled", en);
                            parsedFeatures.put(id, new FeatureConfig(en, obj));
                        }
                    }
                }

                List<MacroConfig> parsedMacros = new ArrayList<>();
                if (rootObj.has("macros") && rootObj.get("macros").isJsonArray()) {
                    JsonArray macArray = rootObj.getAsJsonArray("macros");
                    for (JsonElement elem : macArray) {
                        if (elem.isJsonObject()) {
                            JsonObject mObj = elem.getAsJsonObject();
                            String mId = mObj.has("id") ? mObj.get("id").getAsString() : "";
                            String mName = mObj.has("name") ? mObj.get("name").getAsString() : "";
                            String mKey = mObj.has("keybind") ? mObj.get("keybind").getAsString() : "";
                            List<MacroAction> mActs = new ArrayList<>();
                            if (mObj.has("actions") && mObj.get("actions").isJsonArray()) {
                                for (JsonElement aElem : mObj.getAsJsonArray("actions")) {
                                    if (aElem.isJsonObject()) {
                                        JsonObject aObj = aElem.getAsJsonObject();
                                        String aType = aObj.has("type") ? aObj.get("type").getAsString() : "chat";
                                        String aText = aObj.has("text") ? aObj.get("text").getAsString() : "";
                                        mActs.add(new MacroAction(aType, aText));
                                    }
                                }
                            }
                            parsedMacros.add(new MacroConfig(mId, mName, mKey, mActs, mObj));
                        }
                    }
                }

                this.rawRoot = rootObj;
                this.schema = Math.max(parsedSchema, SCHEMA_VERSION);
                this.suiteEnabled = parsedSuite;
                this.features.clear();
                this.features.putAll(parsedFeatures);
                this.macros.clear();
                this.macros.addAll(parsedMacros);
                this.cosmeticsState = readCosmeticsState();
                readRutaServers();
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to parse config {}: {}; preserving memory state", path, e.getMessage());
        }
        refreshLastModified();
    }

    private CosmeticsState readCosmeticsState() {
        FeatureConfig fc = features.get("cosmetics");
        JsonObject obj = fc != null ? fc.rawObject : null;
        int mask = 0;
        for (int bit : new int[] {CosmeticsState.BIT_ESPALDA, CosmeticsState.BIT_CUELLO,
                CosmeticsState.BIT_CABEZA, CosmeticsState.BIT_ELITROS}) {
            if (stateFlag(obj, "slot_" + slotOf(bit), true)) mask |= bit;
        }
        return new CosmeticsState(
                stateFlag(obj, COSMETICS_OWN, true),
                stateFlag(obj, COSMETICS_OTHERS, true),
                stateFlag(obj, COSMETICS_EMOTES, true),
                stateFlag(obj, COSMETICS_PHYSICS, true),
                mask);
    }

    public static String slotOf(int bit) {
        switch (bit) {
            case CosmeticsState.BIT_ESPALDA: return "espalda";
            case CosmeticsState.BIT_CUELLO: return "cuello";
            case CosmeticsState.BIT_CABEZA: return "cabeza";
            case CosmeticsState.BIT_ELITROS: return "elitros";
            default: return "";
        }
    }

    private static boolean stateFlag(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key)) return fallback;
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            return fallback;
        }
        return el.getAsBoolean();
    }

    public synchronized void maybeReload() {
        try {
            Path path = getConfigPath();
            if (!Files.exists(path)) return;
            long current = Files.getLastModifiedTime(path).toMillis();
            if (current != lastKnownModified) {
                LOGGER.info("Config file changed on disk; reloading {}", path);
                load();
            }
        } catch (Exception e) {
            LOGGER.debug("Config maybeReload check failed: {}", e.getMessage());
        }
    }

    private void refreshLastModified() {
        try {
            Path path = getConfigPath();
            if (Files.exists(path)) {
                lastKnownModified = Files.getLastModifiedTime(path).toMillis();
            }
        } catch (Exception e) {
            LOGGER.debug("Config mtime refresh failed: {}", e.getMessage());
        }
    }

    public synchronized void save() {
        Path path = getConfigPath();
        try {
            Files.createDirectories(path.getParent());
            rawRoot.addProperty("schema", SCHEMA_VERSION);
            this.schema = SCHEMA_VERSION;

            JsonObject suiteObj = rawRoot.has("suite") && rawRoot.get("suite").isJsonObject()
                    ? rawRoot.getAsJsonObject("suite") : new JsonObject();
            suiteObj.addProperty("enabled", suiteEnabled);
            rawRoot.add("suite", suiteObj);

            JsonObject featObj = rawRoot.has("features") && rawRoot.get("features").isJsonObject()
                    ? rawRoot.getAsJsonObject("features") : new JsonObject();
            for (Map.Entry<String, FeatureConfig> entry : features.entrySet()) {
                FeatureConfig fc = entry.getValue();
                JsonObject obj = fc.rawObject;
                obj.addProperty("enabled", fc.enabled);
                featObj.add(entry.getKey(), obj);
            }
            rawRoot.add("features", featObj);

            JsonArray macArray = new JsonArray();
            for (MacroConfig mc : macros) {
                JsonObject mObj = mc.rawObject;
                mObj.addProperty("id", mc.id);
                mObj.addProperty("name", mc.name);
                mObj.addProperty("keybind", mc.keybind);
                JsonArray aArray = new JsonArray();
                for (MacroAction ma : mc.actions) {
                    JsonObject aObj = new JsonObject();
                    aObj.addProperty("type", ma.type);
                    aObj.addProperty("text", ma.text);
                    aArray.add(aObj);
                }
                mObj.add("actions", aArray);
                macArray.add(mObj);
            }
            rawRoot.add("macros", macArray);

            String jsonStr = GSON.toJson(rawRoot);
            Path tmpPath = path.resolveSibling(path.getFileName().toString() + ".tmp");
            Files.write(tmpPath, (jsonStr + "\n").getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicEx) {
                Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING);
            }
            LOGGER.info("Persisted config to {}", path);
            refreshLastModified();
        } catch (Exception e) {
            LOGGER.error("Failed to save config to {}: {}", path, e.getMessage());
        }
    }

    public synchronized boolean isSuiteEnabled() { return suiteEnabled; }

    public synchronized void setSuiteEnabled(boolean enabled) {
        this.suiteEnabled = enabled;
        save();
    }

    public synchronized boolean isFeatureEnabled(String id) {
        if (!suiteEnabled) return false;
        return isFeatureEnabledRaw(id);
    }

    public synchronized boolean isFeatureEnabledRaw(String id) {
        FeatureConfig fc = features.get(id);
        return fc != null && fc.enabled;
    }

    private static final Set<String> THEME_IDS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("oro", "carmesi", "amatista", "esmeralda", "glaciar")));
    private static final Set<String> HUD_THEME_IDS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("cristal", "oro", "minimo", "pixel", "liquido")));

    private JsonObject personalizationObj() {
        return rawRoot != null && rawRoot.has("personalization")
                && rawRoot.get("personalization").isJsonObject()
                ? rawRoot.getAsJsonObject("personalization") : null;
    }

    private String personalizationString(JsonObject p, String key) {
        if (p == null || !p.has(key) || !p.get(key).isJsonPrimitive()
                || !p.get(key).getAsJsonPrimitive().isString()) {
            return null;
        }
        return p.get(key).getAsString();
    }

    public synchronized String theme() {
        String v = personalizationString(personalizationObj(), "theme");
        return v != null && THEME_IDS.contains(v) ? v : "oro";
    }

    public synchronized String hudTheme() {
        String v = personalizationString(personalizationObj(), "hud_theme");
        return v != null && HUD_THEME_IDS.contains(v) ? v : "cristal";
    }

    /** Stores {@code personalization.hud_theme} and persists immediately. */
    public synchronized boolean setHudTheme(String id) {
        if (id == null || !HUD_THEME_IDS.contains(id)) {
            return false;
        }
        if (rawRoot == null) {
            rawRoot = new JsonObject();
        }
        JsonObject p = personalizationObj();
        if (p == null) {
            p = new JsonObject();
            rawRoot.add("personalization", p);
        }
        p.addProperty("hud_theme", id);
        save();
        return true;
    }

    public synchronized String backgroundPack() {
        String v = personalizationString(personalizationObj(), "background");
        return v != null && !v.isEmpty() ? v : null;
    }

    public static final int TAGLINE_MAX = 40;
    private String taglineRaw;
    private String taglineClean;

    public synchronized String tagline() {
        String v = personalizationString(personalizationObj(), "tagline");
        if (v == null) return null;
        if (!v.equals(taglineRaw)) {
            String clean = v.replaceAll("[\\p{Cntrl}\u00a7]", "").trim();
            if (clean.codePointCount(0, clean.length()) > TAGLINE_MAX) {
                clean = clean.substring(0, clean.offsetByCodePoints(0, TAGLINE_MAX)).trim();
            }
            taglineRaw = v;
            taglineClean = clean.isEmpty() ? null : clean;
        }
        return taglineClean;
    }

    public synchronized boolean reducedMotion() {
        JsonObject p = personalizationObj();
        return p != null && p.has("reduced_motion") && p.get("reduced_motion").isJsonPrimitive()
                && p.get("reduced_motion").getAsJsonPrimitive().isBoolean()
                && p.get("reduced_motion").getAsBoolean();
    }

    public synchronized void resetFeaturesToDefaults() {
        for (FeatureRegistry.Feature f : FeatureRegistry.all()) {
            FeatureConfig fc = features.get(f.id());
            if (fc != null) {
                fc.enabled = f.defaultEnabled();
                fc.rawObject.addProperty("enabled", f.defaultEnabled());
            } else {
                features.put(f.id(), new FeatureConfig(f.defaultEnabled(), null));
            }
        }
        this.cosmeticsState = readCosmeticsState();
        save();
    }

    public synchronized void setFeatureEnabled(String id, boolean enabled) {
        FeatureConfig fc = features.get(id);
        if (fc != null) {
            fc.enabled = enabled;
            fc.rawObject.addProperty("enabled", enabled);
        } else {
            JsonObject obj = new JsonObject();
            obj.addProperty("enabled", enabled);
            features.put(id, new FeatureConfig(enabled, obj));
        }
        save();
    }

    public synchronized int[] getFeaturePos(String id) {
        FeatureConfig fc = features.get(id);
        if (fc == null) return null;
        JsonObject o = fc.rawObject;
        if (!o.has("x") || !o.has("y")) return null;
        try {
            return new int[] { o.get("x").getAsInt(), o.get("y").getAsInt() };
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized void setFeaturePos(String id, int x, int y) {
        FeatureConfig fc = features.get(id);
        if (fc == null) {
            fc = new FeatureConfig(false, null);
            features.put(id, fc);
        }
        fc.rawObject.addProperty("x", x);
        fc.rawObject.addProperty("y", y);
        save();
    }

    public synchronized void clearFeaturePos(String id) {
        FeatureConfig fc = features.get(id);
        if (fc != null) {
            fc.rawObject.remove("x");
            fc.rawObject.remove("y");
            save();
        }
    }

    public synchronized List<MacroConfig> getMacros() {
        return Collections.unmodifiableList(new ArrayList<>(macros));
    }

    public static final int MAX_PLAYLISTS = 40;
    public static final int MAX_PLAYLIST_NAME = 40;
    public static final int MAX_PLAYLIST_TRACKS = 500;

    public synchronized JsonObject featureRaw(String id) {
        FeatureConfig config = features.get(id);
        return config == null ? null : config.rawObject;
    }

    /** Reads a numeric primitive inside {@code features.<id>}, returning {@code fallback} when absent/non-numeric. */
    public synchronized double featureDouble(String id, String key, double fallback) {
        JsonObject obj = featureRaw(id);
        if (obj == null || !obj.has(key)) return fallback;
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return fallback;
        double v = el.getAsDouble();
        return Double.isFinite(v) ? v : fallback;
    }

    /** Reads an optional numeric primitive inside {@code features.<id>}, returning {@code null} when absent/null. */
    public synchronized Double featureNullableDouble(String id, String key) {
        JsonObject obj = featureRaw(id);
        if (obj == null || !obj.has(key)) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return null;
        double v = el.getAsDouble();
        return Double.isFinite(v) ? v : null;
    }

    /** Reads a boolean primitive inside {@code features.<id>}, returning {@code fallback} when absent/non-boolean. */
    public synchronized boolean featureBool(String id, String key, boolean fallback) {
        return stateFlag(featureRaw(id), key, fallback);
    }

    public synchronized void setFeatureFlag(String id, String key, boolean value) {
        JsonObject obj = mutableFeature(id);
        obj.addProperty(key, value);
        save();
    }

    public static final String RUTA_FEATURE = "ruta";
    public static final String RUTA_SERVERS_KEY = "servers";
    public static final int MAX_RUTA_SERVERS = 512;

    private volatile Set<String> rutaServers = Collections.emptySet();

    public Set<String> rutaServers() { return rutaServers; }

    public boolean isRutaRouted(String key) { return key != null && rutaServers.contains(key); }

    public synchronized boolean setRutaRouted(String key, boolean routed) {
        if (key == null || key.isEmpty()) return false;
        Set<String> next = new LinkedHashSet<>(rutaServers);
        boolean changed = routed ? next.add(key) : next.remove(key);
        if (!changed) return false;
        if (next.size() > MAX_RUTA_SERVERS) return false;
        JsonObject obj = mutableFeature(RUTA_FEATURE);
        JsonArray array = new JsonArray();
        for (String value : next) {
            array.add(value);
        }
        obj.add(RUTA_SERVERS_KEY, array);
        this.rutaServers = Collections.unmodifiableSet(next);
        save();
        return true;
    }

    private void readRutaServers() {
        Set<String> out = new LinkedHashSet<>();
        JsonObject obj = featureRaw(RUTA_FEATURE);
        if (obj != null && obj.has(RUTA_SERVERS_KEY) && obj.get(RUTA_SERVERS_KEY).isJsonArray()) {
            for (JsonElement element : obj.getAsJsonArray(RUTA_SERVERS_KEY)) {
                if (!element.isJsonPrimitive()) continue;
                String normalized = es.spectral.menu.ruta.RutaProtocol.normalize(element.getAsString());
                if (normalized != null && es.spectral.menu.ruta.RutaProtocol.isEligible(normalized)) {
                    out.add(normalized);
                }
            }
        }
        this.rutaServers = Collections.unmodifiableSet(out);
    }

    public synchronized void setFeatureFlag(String id, String key, double value) {
        JsonObject obj = mutableFeature(id);
        obj.addProperty(key, value);
        save();
    }

    public synchronized void setFeatureFlag(String id, String key, String value) {
        JsonObject obj = mutableFeature(id);
        obj.addProperty(key, value);
        save();
    }

    private JsonObject mutableFeature(String id) {
        FeatureConfig config = features.get(id);
        if (config == null) {
            config = new FeatureConfig(defaultFeatureEnabled(id), null);
            features.put(id, config);
        }
        return config.rawObject;
    }

    public synchronized List<es.spectral.menu.media.MediaPlayer.Playlist> getPlaylists(String id) {
        List<es.spectral.menu.media.MediaPlayer.Playlist> out = new ArrayList<>();
        JsonObject obj = featureRaw(id);
        if (obj == null || !obj.has("playlists") || !obj.get("playlists").isJsonArray()) {
            return out;
        }
        for (JsonElement element : obj.getAsJsonArray("playlists")) {
            if (!element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            String playlistId = entry.has("id") ? entry.get("id").getAsString() : "";
            String name = entry.has("name") ? entry.get("name").getAsString() : "";
            if (playlistId.isEmpty()) continue;
            List<String> tracks = new ArrayList<>();
            if (entry.has("tracks") && entry.get("tracks").isJsonArray()) {
                for (JsonElement track : entry.getAsJsonArray("tracks")) {
                    if (track.isJsonPrimitive()) tracks.add(track.getAsString());
                }
            }
            out.add(new es.spectral.menu.media.MediaPlayer.Playlist(
                    playlistId, clamp(name, MAX_PLAYLIST_NAME), Collections.unmodifiableList(tracks)));
        }
        return out;
    }

    public synchronized void setPlaylists(String id, List<es.spectral.menu.media.MediaPlayer.Playlist> playlists) {
        JsonObject obj = mutableFeature(id);
        JsonArray array = new JsonArray();
        for (es.spectral.menu.media.MediaPlayer.Playlist playlist : playlists) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", playlist.id());
            entry.addProperty("name", clamp(playlist.name(), MAX_PLAYLIST_NAME));
            JsonArray tracks = new JsonArray();
            int count = 0;
            for (String track : playlist.tracks()) {
                if (count++ >= MAX_PLAYLIST_TRACKS) break;
                tracks.add(track);
            }
            entry.add("tracks", tracks);
            array.add(entry);
        }
        obj.add("playlists", array);
        save();
    }

    public synchronized String newPlaylistId(String seed) {
        String base = seed == null ? "" : seed.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "-")
                .replaceAll("^-+|-+$", "");
        if (base.isEmpty()) base = "lista";
        if (base.length() > 24) base = base.substring(0, 24);
        String candidate = base;
        int n = 2;
        while (playlistIdTaken(candidate)) {
            candidate = base + "-" + n++;
        }
        return candidate;
    }

    private boolean playlistIdTaken(String id) {
        JsonObject obj = featureRaw(es.spectral.menu.media.MediaPlayer.FEATURE_ID);
        if (obj == null || !obj.has("playlists") || !obj.get("playlists").isJsonArray()) return false;
        for (JsonElement element : obj.getAsJsonArray("playlists")) {
            if (element.isJsonObject() && element.getAsJsonObject().has("id")
                    && id.equals(element.getAsJsonObject().get("id").getAsString())) {
                return true;
            }
        }
        return false;
    }

    public CosmeticsState cosmeticsState() { return cosmeticsState; }

    public boolean getCosmeticsState(String key) {
        CosmeticsState s = cosmeticsState;
        if (COSMETICS_OWN.equals(key)) return s.own;
        if (COSMETICS_OTHERS.equals(key)) return s.others;
        if (COSMETICS_EMOTES.equals(key)) return s.emotes;
        if (COSMETICS_PHYSICS.equals(key)) return s.physics;
        if (key != null && key.startsWith("slot_")) return s.slotVisible(key.substring(5));
        return true;
    }

    public synchronized void setCosmeticsState(String key, boolean value) {
        if (!isCosmeticsStateKey(key)) return;
        FeatureConfig fc = features.get("cosmetics");
        if (fc == null) {
            fc = new FeatureConfig(defaultFeatureEnabled("cosmetics"), null);
            features.put("cosmetics", fc);
        }
        fc.rawObject.addProperty(key, value);
        this.cosmeticsState = readCosmeticsState();
        save();
    }

    private static boolean defaultFeatureEnabled(String id) {
        FeatureRegistry.Feature feature = FeatureRegistry.findById(id);
        return feature != null && feature.defaultEnabled();
    }

    public static final int MAX_MACROS = 32;
    public static final int MAX_MACRO_NAME = 40;
    public static final int MAX_MACRO_TEXT = 256;

    public synchronized boolean putMacro(String id, String name, String keybind, String actionType, String text) {
        if (id == null || id.isEmpty()) return false;
        String cleanText = clamp(text, MAX_MACRO_TEXT);
        if (cleanText.isEmpty()) return false;
        String cleanName = clamp(name, MAX_MACRO_NAME);
        if (cleanName.isEmpty()) {
            String base = cleanText.startsWith("/") ? cleanText.substring(1) : cleanText;
            cleanName = clamp(base, MAX_MACRO_NAME);
            if (cleanName.isEmpty()) cleanName = id;
        }
        MacroAction action = new MacroAction(cleanText.startsWith("/") ? "command" : actionType, cleanText);
        for (int i = 0; i < macros.size(); i++) {
            MacroConfig existing = macros.get(i);
            if (!existing.id.equals(id)) continue;
            List<MacroAction> actions = new ArrayList<>();
            actions.add(action);
            for (int a = 1; a < existing.actions.size(); a++) {
                actions.add(existing.actions.get(a));
            }
            macros.set(i, new MacroConfig(id, cleanName, keybind, actions, existing.rawObject));
            save();
            return true;
        }
        if (macros.size() >= MAX_MACROS) return false;
        macros.add(new MacroConfig(id, cleanName, keybind, Collections.singletonList(action), null));
        save();
        return true;
    }

    public synchronized boolean removeMacro(String id) {
        if (id == null) return false;
        boolean removed = macros.removeIf(macro -> macro.id.equals(id));
        if (removed) save();
        return removed;
    }

    public synchronized String newMacroId(String seed) {
        String base = seed == null ? "" : seed.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "-")
                .replaceAll("^-+|-+$", "");
        if (base.isEmpty()) base = "macro";
        if (base.length() > 28) base = base.substring(0, 28);
        String candidate = base;
        int n = 2;
        while (macroIdTaken(candidate)) {
            candidate = base + "-" + n++;
        }
        return candidate;
    }

    private boolean macroIdTaken(String id) {
        for (MacroConfig macro : macros) {
            if (macro.id.equals(id)) return true;
        }
        return false;
    }

    private static String clamp(String value, int max) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
