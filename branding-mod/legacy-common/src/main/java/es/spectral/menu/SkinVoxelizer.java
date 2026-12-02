package es.spectral.menu;

import net.minecraft.client.model.geom.ModelPart;

/**
 * Voxelizes player-skin overlay regions into per-pixel 1x1x1 boxes directly on
 * a 1.15.2 / 1.16.5 {@link ModelPart}.
 */
public final class SkinVoxelizer {

    private SkinVoxelizer() {}

    public static void voxelize(ModelPart part, boolean[] occupied, int imgW, int imgH,
            int texU, int texV,
            float minX, float minY, float minZ,
            int sizeX, int sizeY, int sizeZ, float inflate) {
        if (part == null || occupied == null || occupied.length < imgW * imgH) return;
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) return;
        int w = sizeX, h = sizeY, d = sizeZ;
        float maxX = minX + w + inflate - 1.0F;
        float maxY = minY + h + inflate - 1.0F;
        float maxZ = minZ + d + inflate - 1.0F;
        float loX = minX - inflate;
        float loY = minY - inflate;
        float loZ = minZ - inflate;

        // -X (west) and +X (east) slabs
        for (int k = 0; k < d; k++) {
            for (int j = 0; j < h; j++) {
                int px = texU + (d - 1 - k);
                int py = texV + d + j;
                if (isSolid(occupied, imgW, imgH, px, py)) {
                    part.texOffs(px, py - 1).addBox(loX, minY + j, minZ + k, 1.0F, 1.0F, 1.0F, 0.0F);
                }
                int ex = texU + d + w + k;
                if (isSolid(occupied, imgW, imgH, ex, py)) {
                    part.texOffs(ex - 2, py - 1).addBox(maxX, minY + j, minZ + k, 1.0F, 1.0F, 1.0F, 0.0F);
                }
            }
        }

        // -Z (north) and +Z (south) slabs
        for (int i = 0; i < w; i++) {
            for (int j = 0; j < h; j++) {
                int px = texU + d + i;
                int py = texV + d + j;
                if (isSolid(occupied, imgW, imgH, px, py)) {
                    part.texOffs(px - 1, py - 1).addBox(minX + i, minY + j, loZ, 1.0F, 1.0F, 1.0F, 0.0F);
                }
                int sx = texU + d + w + d + (w - 1 - i);
                if (isSolid(occupied, imgW, imgH, sx, py)) {
                    part.texOffs(sx - 3, py - 1).addBox(minX + i, minY + j, maxZ, 1.0F, 1.0F, 1.0F, 0.0F);
                }
            }
        }

        // -Y (down) and +Y (up) slabs
        for (int i = 0; i < w; i++) {
            for (int k = 0; k < d; k++) {
                int px = texU + d + (w - 1 - i);
                int py = texV + (d - 1 - k);
                if (isSolid(occupied, imgW, imgH, px, py)) {
                    part.texOffs(px - 1, py).addBox(minX + i, loY, minZ + k, 1.0F, 1.0F, 1.0F, 0.0F);
                }
                int ux = texU + d + w + (w - 1 - i);
                if (isSolid(occupied, imgW, imgH, ux, py)) {
                    part.texOffs(ux - 2, py).addBox(minX + i, maxY, minZ + k, 1.0F, 1.0F, 1.0F, 0.0F);
                }
            }
        }
    }

    private static boolean isSolid(boolean[] occupied, int imgW, int imgH, int x, int y) {
        if (x < 0 || y < 0 || x >= imgW || y >= imgH) return false;
        return occupied[y * imgW + x];
    }
}
