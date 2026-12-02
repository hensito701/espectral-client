package es.spectral.menu;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

/**
 * Per-skin voxelized overlay parts cache ("3D Skin Layers") for MC 1.15.2 / 1.16.5.
 *
 * <p>Captures skin alpha snapshots via {@code HttpTextureMixin} as skins finish
 * downloading (falling back to {@code ResourceManager} for built-in Steve/Alex
 * skins), then builds 6 voxelized {@link ModelPart}s (hat, jacket, leftSleeve,
 * rightSleeve, leftPants, rightPants) rendered in place of the flat vanilla
 * overlay boxes.
 */
public final class SkinModelCache {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final int MAX_ENTRIES = 64;
    private static final int MAX_IMAGE_DIM = 256;

    public static final class VoxelSet {
        public final ModelPart hat;
        public final ModelPart jacket;
        public final ModelPart leftSleeve;
        public final ModelPart rightSleeve;
        public final ModelPart leftPants;
        public final ModelPart rightPants;

        VoxelSet(ModelPart hat, ModelPart jacket, ModelPart leftSleeve, ModelPart rightSleeve,
                ModelPart leftPants, ModelPart rightPants) {
            this.hat = hat;
            this.jacket = jacket;
            this.leftSleeve = leftSleeve;
            this.rightSleeve = rightSleeve;
            this.leftPants = leftPants;
            this.rightPants = rightPants;
        }
    }

    private static final class Snapshot {
        final boolean[] occupied;
        final int w, h;
        Snapshot(boolean[] occupied, int w, int h) { this.occupied = occupied; this.w = w; this.h = h; }
    }

    private static final class CacheKey {
        final ResourceLocation id;
        final boolean slim;
        CacheKey(ResourceLocation id, boolean slim) { this.id = id; this.slim = slim; }
        @Override public boolean equals(Object o) {
            if (!(o instanceof CacheKey)) return false;
            CacheKey k = (CacheKey) o;
            return slim == k.slim && Objects.equals(id, k.id);
        }
        @Override public int hashCode() { return Objects.hash(id, slim); }
    }

    private static final Map<ResourceLocation, Snapshot> SNAPSHOTS =
            new LinkedHashMap<ResourceLocation, Snapshot>(MAX_ENTRIES + 1, 0.75F, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<ResourceLocation, Snapshot> eldest) {
                    return size() > MAX_ENTRIES * 2;
                }
            };

    private static final Map<CacheKey, VoxelSet> MODELS =
            new LinkedHashMap<CacheKey, VoxelSet>(MAX_ENTRIES + 1, 0.75F, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<CacheKey, VoxelSet> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };

    private SkinModelCache() {}

    /** Called by HttpTextureMixin right before the downloaded skin NativeImage is uploaded & closed. */
    public static synchronized void captureSkin(ResourceLocation id, NativeImage pixels) {
        if (id == null || pixels == null) return;
        try {
            int w = pixels.getWidth();
            int h = pixels.getHeight();
            if (w <= 0 || h <= 0 || w > MAX_IMAGE_DIM || h > MAX_IMAGE_DIM) return;
            SNAPSHOTS.put(id, new Snapshot(snapshot(pixels, w, h), w, h));
            MODELS.remove(new CacheKey(id, false));
            MODELS.remove(new CacheKey(id, true));
        } catch (RuntimeException ignored) {
        }
    }

    public static synchronized void clear() {
        if (!MODELS.isEmpty()) {
            MODELS.clear();
            LOGGER.info("3D Skin Layers: cleared voxel model cache");
        }
    }

    public static synchronized VoxelSet getOrBuild(Minecraft minecraft, ResourceLocation skinId, boolean slim) {
        if (minecraft == null || skinId == null) return null;
        CacheKey key = new CacheKey(skinId, slim);
        VoxelSet cached = MODELS.get(key);
        if (cached != null) return cached;

        Snapshot snap = SNAPSHOTS.get(skinId);
        if (snap == null) {
            snap = readFromResources(minecraft, skinId);
            if (snap != null) SNAPSHOTS.put(skinId, snap);
        }
        if (snap == null) return null;

        try {
            VoxelSet built = build(snap.occupied, snap.w, snap.h, slim);
            MODELS.put(key, built);
            return built;
        } catch (RuntimeException e) {
            LOGGER.warn("3D Skin Layers: failed to bake voxel model for {}", skinId, e);
            return null;
        }
    }

    private static Snapshot readFromResources(Minecraft minecraft, ResourceLocation skinId) {
        try {
            Resource res = minecraft.getResourceManager().getResource(skinId);
            if (res == null) return null;
            try (InputStream in = res.getInputStream(); NativeImage img = NativeImage.read(in)) {
                int w = img.getWidth();
                int h = img.getHeight();
                if (w <= 0 || h <= 0 || w > MAX_IMAGE_DIM || h > MAX_IMAGE_DIM) return null;
                return new Snapshot(snapshot(img, w, h), w, h);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean[] snapshot(NativeImage pixels, int width, int height) {
        boolean[] occupancy = new boolean[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                occupancy[y * width + x] = (pixels.getPixelRGBA(x, y) >>> 24) != 0;
            }
        }
        return occupancy;
    }

    private static VoxelSet build(boolean[] occ, int imgW, int imgH, boolean slim) {
        int armW = slim ? 3 : 4;
        ModelPart hat = buildSlot(occ, imgW, imgH, 32, 0, -4.0F, -8.0F, -4.0F, 8, 8, 8, 0.5F);
        ModelPart jacket = buildSlot(occ, imgW, imgH, 16, 32, -4.0F, 0.0F, -2.0F, 8, 12, 4, 0.25F);
        ModelPart leftSleeve = buildSlot(occ, imgW, imgH, 48, 48, -1.0F, -2.0F, -2.0F, armW, 12, 4, 0.25F);
        ModelPart rightSleeve = buildSlot(occ, imgW, imgH, 40, 32, slim ? -2.0F : -3.0F, -2.0F, -2.0F, armW, 12, 4, 0.25F);
        ModelPart leftPants = buildSlot(occ, imgW, imgH, 0, 48, -2.0F, 0.0F, -2.0F, 4, 12, 4, 0.25F);
        ModelPart rightPants = buildSlot(occ, imgW, imgH, 0, 32, -2.0F, 0.0F, -2.0F, 4, 12, 4, 0.25F);
        return new VoxelSet(hat, jacket, leftSleeve, rightSleeve, leftPants, rightPants);
    }

    private static ModelPart buildSlot(boolean[] occ, int imgW, int imgH,
            int texU, int texV, float minX, float minY, float minZ,
            int sizeX, int sizeY, int sizeZ, float inflate) {
        if (texU < 0 || texV < 0 || texU + 2 * (sizeX + sizeZ) > imgW || texV + sizeZ + sizeY > imgH) {
            return null;
        }
        ModelPart part = new ModelPart(64, 64, 0, 0);
        SkinVoxelizer.voxelize(part, occ, imgW, imgH, texU, texV, minX, minY, minZ, sizeX, sizeY, sizeZ, inflate);
        return part;
    }
}
