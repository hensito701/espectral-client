package es.spectral.menu;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Canonical in-game feature registry (Java 8 port). */
public final class FeatureRegistry {

    private static final String REGISTRY_RESOURCE = "assets/espectral-menu/suite-registry.json";
    private static final Logger LOGGER = LogManager.getLogger("espectral-client");

    public static final class Feature {
        private final String id;
        private final String category;
        private final String kind;
        private final boolean defaultEnabled;
        private final String keybind;

        public Feature(String id, String category, String kind, boolean defaultEnabled, String keybind) {
            this.id = id;
            this.category = category;
            this.kind = kind;
            this.defaultEnabled = defaultEnabled;
            this.keybind = keybind;
        }

        public String id() { return id; }
        public String category() { return category; }
        public String kind() { return kind; }
        public boolean defaultEnabled() { return defaultEnabled; }
        public String keybind() { return keybind; }

        public boolean isManaged() { return "managed".equalsIgnoreCase(kind); }
        public boolean isOwned() { return "owned".equalsIgnoreCase(kind); }
    }

    private static final List<Feature> ALL;
    private static final List<String> CATEGORY_IDS;
    private static final boolean LOADED;

    static {
        List<Feature> features = new ArrayList<>();
        List<String> categories = new ArrayList<>();
        boolean loaded = false;
        try (InputStream in = FeatureRegistry.class.getClassLoader().getResourceAsStream(REGISTRY_RESOURCE)) {
            if (in == null) {
                LOGGER.warn("Suite registry resource {} missing from jar; behaving as an empty registry",
                        REGISTRY_RESOURCE);
            } else {
                JsonElement root = new JsonParser().parse(
                        new InputStreamReader(in, StandardCharsets.UTF_8));
                if (root != null && root.isJsonObject()) {
                    JsonObject rootObj = root.getAsJsonObject();
                    if (rootObj.has("categories") && rootObj.get("categories").isJsonArray()) {
                        for (JsonElement elem : rootObj.getAsJsonArray("categories")) {
                            if (elem.isJsonObject()) {
                                JsonObject catObj = elem.getAsJsonObject();
                                if (catObj.has("id")) {
                                    String catId = catObj.get("id").getAsString();
                                    if (catId != null && !catId.isEmpty() && !categories.contains(catId)) {
                                        categories.add(catId);
                                    }
                                }
                            }
                        }
                    }
                    if (rootObj.has("features") && rootObj.get("features").isJsonArray()) {
                        JsonArray featArray = rootObj.getAsJsonArray("features");
                        for (JsonElement elem : featArray) {
                            if (!elem.isJsonObject()) continue;
                            JsonObject obj = elem.getAsJsonObject();
                            if (!obj.has("id") || obj.get("id").isJsonNull()) continue;
                            String id = obj.get("id").getAsString();
                            if (id == null || id.isEmpty()) continue;
                            String category = obj.has("category") && !obj.get("category").isJsonNull()
                                    ? obj.get("category").getAsString() : "";
                            String kind = obj.has("kind") && !obj.get("kind").isJsonNull()
                                    ? obj.get("kind").getAsString() : "owned";
                            boolean defaultEnabled = obj.has("default_enabled")
                                    && obj.get("default_enabled").isJsonPrimitive()
                                    && obj.get("default_enabled").getAsJsonPrimitive().isBoolean()
                                    && obj.get("default_enabled").getAsBoolean();
                            String keybind = obj.has("keybind") && !obj.get("keybind").isJsonNull()
                                    ? obj.get("keybind").getAsString() : null;
                            features.add(new Feature(id, category != null ? category : "",
                                    kind != null ? kind : "owned", defaultEnabled, keybind));
                            if (category != null && !category.isEmpty() && !categories.contains(category)) {
                                categories.add(category);
                            }
                        }
                    }
                }
                loaded = !features.isEmpty();
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to parse suite registry resource {}; behaving as an empty registry: {}",
                    REGISTRY_RESOURCE, e.getMessage());
            features.clear();
            categories.clear();
        }
        ALL = Collections.unmodifiableList(features);
        CATEGORY_IDS = Collections.unmodifiableList(categories);
        LOADED = loaded;
    }

    private FeatureRegistry() {}

    public static List<Feature> all() { return ALL; }

    public static List<Feature> byCategory(String id) {
        if (id == null || id.equalsIgnoreCase("all")) return ALL;
        List<Feature> out = new ArrayList<>();
        for (Feature f : ALL) {
            if (f.category().equalsIgnoreCase(id)) out.add(f);
        }
        return Collections.unmodifiableList(out);
    }

    public static Feature findById(String id) {
        if (id == null) return null;
        for (Feature f : ALL) {
            if (f.id().equalsIgnoreCase(id)) return f;
        }
        return null;
    }

    public static List<String> categoryIds() { return CATEGORY_IDS; }
    public static boolean isLoaded() { return LOADED; }
    public static String nameKey(String id) { return "espectral.feature." + id + ".name"; }
    public static String descriptionKey(String id) { return "espectral.feature." + id + ".description"; }
    public static String categoryKey(String categoryId) { return "espectral.category." + categoryId; }
}
