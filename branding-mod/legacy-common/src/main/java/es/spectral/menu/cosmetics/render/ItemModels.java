package es.spectral.menu.cosmetics.render;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.cosmetics.Catalog;

/**
 * Generic cosmetic model loader & renderer for MC 1.15.2 / 1.16.5.
 * Directly builds {@link ModelPart} hierarchies from the compiled model JSONs
 * under {@code assets/espectral-menu/cosmetics/models/<id>.json}.
 */
public final class ItemModels {

    public static final String DIR_PROPERTY = "espectral.cosmetics.dir";
    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final String MODEL_PATH = "assets/espectral-menu/cosmetics/models/";
    private static final String DEV_TEXTURE_PATH = "textures/cosmetics_dev/";

    static final String[] PARTS = {"head", "body", "right_arm", "left_arm", "right_leg", "left_leg"};
    private static final Set<String> EQUIPPABLE_SLOTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("espalda", "cuello", "cabeza")));

    private static final Map<String, Item> ITEMS = new ConcurrentHashMap<>();
    private static final Map<String, ResourceLocation> DEV_TEXTURES = new ConcurrentHashMap<>();
    private static final Map<String, Long> MTIMES = new HashMap<>();

    private static Path devDir;
    private static long lastScanMs;
    private static boolean warmed;

    private ItemModels() {}

    public static Item item(String id) {
        if (id == null) return null;
        Item cached = ITEMS.get(id);
        if (cached != null) return cached.missing ? null : cached;
        Item loaded = loadBundled(id);
        if (loaded == null) {
            Catalog.Item catalogItem = Catalog.get().item(id);
            if (catalogItem != null && EQUIPPABLE_SLOTS.contains(catalogItem.slot())) {
                LOGGER.warn("[espectral] cosmetic {} has no model file; it renders nothing", id);
            }
        }
        ITEMS.put(id, loaded == null ? Item.MISSING : loaded);
        return loaded;
    }

    public static int specCount(String id) {
        Item item = item(id);
        return item == null ? 0 : item.specs.length;
    }

    public static ResourceLocation texture(String id) {
        ResourceLocation dev = DEV_TEXTURES.get(id);
        return dev != null ? dev : CosmeticTextures.texture(id);
    }

    public static void rest(String id, MotionDriver.State[] states) {
        Item item = item(id);
        if (item == null || states == null) return;
        int n = Math.min(item.specs.length, states.length);
        for (int i = 0; i < n; i++) MotionDriver.neutral(item.specs[i], states[i]);
    }

    public static void step(String id, MotionDriver.State[] states, MotionDriver.Input in) {
        Item item = item(id);
        if (item == null || states == null) return;
        int n = Math.min(item.specs.length, states.length);
        for (int i = 0; i < n; i++) MotionDriver.step(item.specs[i], states[i], in);
    }

    public static void tick(Minecraft minecraft) {
        warm();
        String prop = System.getProperty(DIR_PROPERTY);
        if (prop == null || prop.trim().isEmpty()) {
            if (devDir != null) closeDev();
            return;
        }
        long now = Util.getMillis();
        if (now - lastScanMs < 1000L) return;
        lastScanMs = now;
        Path dir = resolveDir(prop);
        if (dir == null) {
            if (devDir != null) closeDev();
            return;
        }
        if (!dir.equals(devDir)) {
            closeDev();
            devDir = dir;
            LOGGER.info("[espectral] cosmetics hot reload watching {}", dir);
        }
        try {
            scan(dir);
        } catch (RuntimeException e) {
            LOGGER.warn("[espectral] cosmetics hot reload failed: {}", e.toString());
        }
    }

    private static void warm() {
        if (warmed) return;
        warmed = true;
        for (Catalog.Item item : Catalog.get().items()) {
            if (!EQUIPPABLE_SLOTS.contains(item.slot())) continue;
            item(item.id());
        }
    }

    private static Path resolveDir(String prop) {
        try {
            Path path = Paths.get(prop.trim());
            return Files.isDirectory(path) ? path : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void scan(Path dir) {
        Path models = dir.resolve("models");
        Path textures = dir.resolve("textures");
        if (!Files.isDirectory(models)) {
            Path assets = dir.resolve("assets").resolve("espectral-menu");
            if (!Files.isDirectory(assets.resolve("cosmetics").resolve("models"))) return;
            models = assets.resolve("cosmetics").resolve("models");
            textures = assets.resolve("textures").resolve("cosmetics");
        }
        for (Catalog.Item catalogItem : Catalog.get().items()) {
            String id = catalogItem.id();
            if (!EQUIPPABLE_SLOTS.contains(catalogItem.slot())) continue;
            scanModel(id, models.resolve(id + ".json"));
            scanTexture(id, textures.resolve(id + ".png"));
        }
    }

    private static void scanModel(String id, Path file) {
        String key = "m:" + id;
        long mtime = mtime(file);
        Long prev = MTIMES.get(key);
        if (mtime <= 0L) {
            if (prev != null) { MTIMES.remove(key); ITEMS.remove(id); }
            return;
        }
        if (prev != null && prev == mtime) return;
        MTIMES.put(key, mtime);
        Item loaded = loadFile(id, file);
        ITEMS.put(id, loaded == null ? Item.MISSING : loaded);
    }

    private static void scanTexture(String id, Path file) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        String key = "t:" + id;
        long mtime = mtime(file);
        Long prev = MTIMES.get(key);
        if (mtime <= 0L) {
            if (prev != null) {
                MTIMES.remove(key);
                ResourceLocation old = DEV_TEXTURES.remove(id);
                if (old != null) minecraft.getTextureManager().release(old);
            }
            return;
        }
        if (prev != null && prev == mtime) return;
        NativeImage image = null;
        try {
            try (InputStream in = Files.newInputStream(file)) { image = NativeImage.read(in); }
            ResourceLocation dev = new ResourceLocation(CosmeticTextures.NAMESPACE, DEV_TEXTURE_PATH + id + ".png");
            DynamicTexture texture = new DynamicTexture(image);
            image = null;
            minecraft.getTextureManager().register(dev, texture);
            DEV_TEXTURES.put(id, dev);
            MTIMES.put(key, mtime);
        } catch (Exception e) {
            if (image != null) image.close();
        }
    }

    private static long mtime(Path file) {
        try { return Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toMillis() : 0L; }
        catch (Exception e) { return 0L; }
    }

    private static void closeDev() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            for (ResourceLocation id : DEV_TEXTURES.values()) minecraft.getTextureManager().release(id);
        }
        DEV_TEXTURES.clear();
        for (String key : MTIMES.keySet()) {
            if (key.startsWith("m:")) ITEMS.remove(key.substring(2));
        }
        MTIMES.clear();
        devDir = null;
        lastScanMs = 0L;
    }

    private static Item loadBundled(String id) {
        String path = MODEL_PATH + id + ".json";
        try (InputStream in = ItemModels.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) return null;
            return parse(id, new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject(), path);
        } catch (Exception e) {
            LOGGER.warn("[espectral] cosmetic model {} could not be read: {}", path, e.toString());
            return null;
        }
    }

    private static Item loadFile(String id, Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return parse(id, new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject(), file.toString());
        } catch (Exception e) {
            LOGGER.warn("[espectral] cosmetic model {} could not be read: {}", file, e.toString());
            return null;
        }
    }

    private static Item parse(String id, JsonObject root, String source) {
        int texW = 64, texH = 32;
        if (root.has("texture") && root.get("texture").isJsonObject()) {
            JsonObject texture = root.getAsJsonObject("texture");
            texW = intOr(texture, "width", 64);
            texH = intOr(texture, "height", 32);
        }
        String render = stringOr(root, "render", "cutout");
        String hideWith = stringOr(root, "hide_with", defaultHide(id));

        JsonArray partsJson = root.getAsJsonArray("parts");
        if (partsJson == null || partsJson.size() == 0) return null;

        List<Part> parts = new ArrayList<>(partsJson.size());
        List<MotionDriver.Spec> specs = new ArrayList<>();
        for (JsonElement element : partsJson) {
            Part part = bakePart(id, element.getAsJsonObject(), texW, texH, render, specs);
            if (part != null) parts.add(part);
        }
        if (parts.isEmpty()) return null;
        return new Item(id, hideWith, Collections.unmodifiableList(parts), specs.toArray(new MotionDriver.Spec[0]));
    }

    private static String defaultHide(String id) {
        Catalog.Item item = Catalog.get().item(id);
        if (item == null) return "none";
        if ("cabeza".equals(item.slot())) return "hat";
        if ("espalda".equals(item.slot())) return "cape";
        return "none";
    }

    private static Part bakePart(String id, JsonObject partJson, int texW, int texH,
            String render, List<MotionDriver.Spec> specs) {
        String partName = stringOr(partJson, "part", null);
        if (partName == null || !isPlayerPart(partName)) return null;
        JsonArray bonesJson = partJson.getAsJsonArray("bones");
        if (bonesJson == null || bonesJson.size() == 0) return null;

        Map<String, BoneDef> byName = new LinkedHashMap<>();
        for (JsonElement element : bonesJson) {
            BoneDef def = BoneDef.parse(element.getAsJsonObject());
            if (def == null) return null;
            if (byName.put(def.name, def) != null) return null;
        }
        for (BoneDef def : byName.values()) {
            for (String childName : def.childNames) {
                BoneDef child = byName.get(childName);
                if (child == null || child.parent != null) return null;
                child.parent = def;
                def.children.add(child);
            }
        }

        ModelPart rootPart = new ModelPart(texW, texH, 0, 0);
        Map<String, ModelPart> builtParts = new LinkedHashMap<>();
        for (BoneDef def : byName.values()) {
            if (def.parent == null) buildBone(rootPart, def, texW, texH, builtParts);
        }

        List<Bone> bones = new ArrayList<>(byName.size());
        for (BoneDef def : byName.values()) {
            ModelPart mp = builtParts.get(def.name);
            if (mp == null) return null;
            bones.add(new Bone(def, mp));
        }
        for (Bone bone : bones) {
            for (JsonElement element : bone.def.motion) {
                MotionDriver.Spec spec = parseDriver(element.getAsJsonObject());
                if (spec == null) continue;
                bone.attach(spec, specs.size());
                specs.add(spec);
            }
        }
        return new Part(id, partName, "translucent".equals(render), rootPart, bones.toArray(new Bone[0]));
    }

    private static void buildBone(ModelPart parent, BoneDef def, int texW, int texH,
            Map<String, ModelPart> out) {
        ModelPart mp = new ModelPart(texW, texH, 0, 0);
        mp.setPos(def.px, def.py, def.pz);
        mp.xRot = def.rx;
        mp.yRot = def.ry;
        mp.zRot = def.rz;
        for (Cube cube : def.cubes) {
            mp.texOffs(cube.u, cube.v);
            mp.mirror = cube.mirror;
            mp.addBox(cube.x, cube.y, cube.z, cube.w, cube.h, cube.d, cube.inflate, cube.mirror);
        }
        parent.addChild(mp);
        out.put(def.name, mp);
        for (BoneDef child : def.children) buildBone(mp, child, texW, texH, out);
    }

    private static MotionDriver.Spec parseDriver(JsonObject json) {
        MotionDriver.Spec spec = new MotionDriver.Spec();
        int type = MotionDriver.typeOf(stringOr(json, "type", null));
        if (type < 0) return null;
        spec.type = (byte) type;
        spec.axis = MotionDriver.axisOf(stringOr(json, "axis", "x"));
        switch (type) {
            case MotionDriver.TYPE_SWING:
                spec.rest = floatOr(json, "rest", 0f);
                spec.min = floatOr(json, "min", spec.rest);
                spec.max = floatOr(json, "max", spec.rest);
                spec.stiffness = clamp(floatOr(json, "stiffness", 0.18f), 0.02f, 0.6f);
                spec.damping = clamp(floatOr(json, "damping", 0.82f), 0.5f, 0.98f);
                spec.drag = floatOr(json, "drag", 0f);
                spec.fall = floatOr(json, "fall", 0f);
                spec.turn = floatOr(json, "turn", 0f);
                spec.sway = floatOr(json, "sway", 0f);
                break;
            case MotionDriver.TYPE_REACT:
                readOffsets(json, "sneak", spec.sneak);
                readOffsets(json, "sprint", spec.sprint);
                readOffsets(json, "airborne", spec.airborne);
                readOffsets(json, "glide", spec.glide);
                readOffsets(json, "swim", spec.swim);
                spec.rate = clamp(floatOr(json, "rate", 0.2f), 0.05f, 1f);
                break;
            case MotionDriver.TYPE_HEAD_TURN:
                spec.gain = floatOr(json, "gain", 1f);
                spec.maxAngle = floatOr(json, "max", 30f);
                spec.decay = clamp(floatOr(json, "decay", 0.8f), 0.5f, 0.95f);
                break;
            case MotionDriver.TYPE_LAND:
                spec.impulse = floatOr(json, "impulse", 0f);
                spec.decay = clamp(floatOr(json, "decay", 0.8f), 0.5f, 0.95f);
                break;
            case MotionDriver.TYPE_FLAP:
                spec.closed = floatOr(json, "closed", 0f);
                spec.open = floatOr(json, "open", 0f);
                spec.beat = floatOr(json, "beat", 0f);
                spec.beatSpeed = floatOr(json, "beat_speed", 0.3f);
                break;
            default:
                break;
        }
        return spec;
    }

    private static void readOffsets(JsonObject json, String key, float[] out) {
        if (!json.has(key) || !json.get(key).isJsonObject()) return;
        JsonObject offsets = json.getAsJsonObject(key);
        out[0] = floatOr(offsets, "x", 0f);
        out[1] = floatOr(offsets, "y", 0f);
        out[2] = floatOr(offsets, "z", 0f);
    }

    private static boolean isPlayerPart(String name) {
        for (String part : PARTS) if (part.equals(name)) return true;
        return false;
    }

    public static final class Item {
        static final Item MISSING = new Item("", "none", Collections.emptyList(), new MotionDriver.Spec[0], true);
        public final String id;
        public final String hideWith;
        public final List<Part> parts;
        final MotionDriver.Spec[] specs;
        final boolean missing;

        Item(String id, String hideWith, List<Part> parts, MotionDriver.Spec[] specs) {
            this(id, hideWith, parts, specs, false);
        }

        private Item(String id, String hideWith, List<Part> parts, MotionDriver.Spec[] specs, boolean missing) {
            this.id = id; this.hideWith = hideWith; this.parts = parts;
            this.specs = specs; this.missing = missing;
        }
    }

    public static final class Part {
        public final String part;
        private final String itemId;
        private final boolean translucent;
        private final ModelPart root;
        private final Bone[] bones;

        Part(String itemId, String part, boolean translucent, ModelPart root, Bone[] bones) {
            this.itemId = itemId;
            this.part = part;
            this.translucent = translucent;
            this.root = root;
            this.bones = bones;
        }

        public RenderType renderType(ResourceLocation tex) {
            return translucent ? CosmeticTextures.cloth(tex) : CosmeticTextures.cutout(tex);
        }

        public void setupAnim(AbstractClientPlayer player) {
            WearerSims.Entry entry = player != null ? WearerSims.lookup(player.getUUID()) : null;
            MotionDriver.State[] states = entry == null ? null : entry.statesFor(itemId);
            if (states == null) {
                for (Bone bone : bones) bone.rest();
                return;
            }
            for (Bone bone : bones) bone.pose(states);
        }

        public void renderToBuffer(PoseStack pose, VertexConsumer consumer, int light, int overlay) {
            root.render(pose, consumer, light, overlay);
        }
    }

    static final class Bone {
        final BoneDef def;
        final ModelPart part;
        final float restX, restY, restZ;
        private final List<MotionDriver.Spec> drivers = new ArrayList<>(2);
        private int[] indices = new int[0];

        Bone(BoneDef def, ModelPart part) {
            this.def = def; this.part = part;
            this.restX = def.rx; this.restY = def.ry; this.restZ = def.rz;
        }

        void attach(MotionDriver.Spec spec, int index) {
            drivers.add(spec);
            int[] grown = new int[indices.length + 1];
            System.arraycopy(indices, 0, grown, 0, indices.length);
            grown[indices.length] = index;
            indices = grown;
        }

        void rest() {
            part.xRot = restX;
            part.yRot = restY;
            part.zRot = restZ;
        }

        void pose(MotionDriver.State[] states) {
            float dx = 0f, dy = 0f, dz = 0f;
            float[] add = SCRATCH.get();
            for (int i = 0; i < indices.length; i++) {
                int index = indices[i];
                if (index >= states.length) break;
                MotionDriver.accumulate(drivers.get(i), states[index], add);
                dx += add[0]; dy += add[1]; dz += add[2];
            }
            part.xRot = restX + dx;
            part.yRot = restY + dy;
            part.zRot = restZ + dz;
        }
    }

    private static final ThreadLocal<float[]> SCRATCH = ThreadLocal.withInitial(() -> new float[3]);

    static final class BoneDef {
        String name;
        float px, py, pz;
        float rx, ry, rz;
        final List<String> childNames = new ArrayList<>(2);
        final List<BoneDef> children = new ArrayList<>(2);
        final List<Cube> cubes = new ArrayList<>(2);
        final List<JsonElement> motion = new ArrayList<>(1);
        BoneDef parent;

        static BoneDef parse(JsonObject json) {
            BoneDef def = new BoneDef();
            def.name = stringOr(json, "name", null);
            if (def.name == null) return null;
            float[] pivot = floats(json.getAsJsonArray("pivot"), 3);
            def.px = pivot[0]; def.py = pivot[1]; def.pz = pivot[2];
            float[] rotation = floats(json.getAsJsonArray("rotation"), 3);
            def.rx = rotation[0]; def.ry = rotation[1]; def.rz = rotation[2];
            JsonArray children = json.getAsJsonArray("children");
            if (children != null) for (JsonElement c : children) def.childNames.add(c.getAsString());
            JsonArray cubes = json.getAsJsonArray("cubes");
            if (cubes != null) for (JsonElement c : cubes) def.cubes.add(Cube.parse(c.getAsJsonObject()));
            JsonArray motion = json.getAsJsonArray("motion");
            if (motion != null) for (JsonElement d : motion) def.motion.add(d);
            return def;
        }
    }

    static final class Cube {
        float x, y, z, w, h, d, inflate;
        int u, v;
        boolean mirror;

        static Cube parse(JsonObject json) {
            Cube cube = new Cube();
            float[] from = floats(json.getAsJsonArray("from"), 3);
            float[] size = floats(json.getAsJsonArray("size"), 3);
            cube.x = from[0]; cube.y = from[1]; cube.z = from[2];
            cube.w = size[0]; cube.h = size[1]; cube.d = size[2];
            float[] uv = floats(json.getAsJsonArray("uv"), 2);
            cube.u = Math.round(uv[0]); cube.v = Math.round(uv[1]);
            cube.inflate = floatOr(json, "inflate", 0f);
            cube.mirror = boolOr(json, "mirror", false);
            return cube;
        }
    }

    private static String stringOr(JsonObject json, String key, String fallback) {
        if (json == null || !json.has(key) || json.get(key).isJsonNull()) return fallback;
        return json.get(key).getAsString();
    }

    private static float floatOr(JsonObject json, String key, float fallback) {
        if (json == null || !json.has(key) || !json.get(key).isJsonPrimitive()) return fallback;
        return json.get(key).getAsFloat();
    }

    private static int intOr(JsonObject json, String key, int fallback) {
        if (json == null || !json.has(key) || !json.get(key).isJsonPrimitive()) return fallback;
        return json.get(key).getAsInt();
    }

    private static boolean boolOr(JsonObject json, String key, boolean fallback) {
        if (json == null || !json.has(key) || !json.get(key).isJsonPrimitive()) return fallback;
        return json.get(key).getAsBoolean();
    }

    private static float[] floats(JsonArray array, int count) {
        float[] out = new float[count];
        if (array != null) {
            for (int i = 0; i < count && i < array.size(); i++) out[i] = array.get(i).getAsFloat();
        }
        return out;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : Math.min(value, max);
    }
}
