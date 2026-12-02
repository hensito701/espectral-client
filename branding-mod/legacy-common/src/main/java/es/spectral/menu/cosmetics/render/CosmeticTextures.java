package es.spectral.menu.cosmetics.render;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/** Bundled cosmetic textures & vanilla render types (1.15.2 / 1.16.5). */
public final class CosmeticTextures {

    public static final String NAMESPACE = "espectral-menu";

    public static final ResourceLocation ELYTRA_VIDRIERA = tex("elitros_vidriera");
    public static final ResourceLocation[] ELYTRA_NEBULOSA = frames("elitros_nebulosa");
    public static final ResourceLocation[] ELYTRA_CENIZA = frames("elitros_ceniza");
    public static final int FRAME_COUNT = 8;
    public static final int FRAME_TICKS = 4;

    private CosmeticTextures() {}

    public static ResourceLocation texture(String id) { return tex(id); }

    private static ResourceLocation tex(String name) {
        return new ResourceLocation(NAMESPACE, "textures/cosmetics/" + name + ".png");
    }

    private static ResourceLocation[] frames(String base) {
        ResourceLocation[] out = new ResourceLocation[FRAME_COUNT];
        for (int i = 0; i < FRAME_COUNT; i++) out[i] = tex(base + "_" + i);
        return out;
    }

    public static ResourceLocation animatedFrame(ResourceLocation[] frames, int tick, boolean reducedMotion) {
        return frames[frameAt(tick, reducedMotion)];
    }

    public static RenderType cloth(ResourceLocation id) {
        return RenderType.entityTranslucent(id, false);
    }

    public static RenderType cutout(ResourceLocation id) {
        return RenderType.entityCutout(id);
    }

    public static int frameAt(int tick, boolean reducedMotion) {
        if (reducedMotion) return 0;
        return Math.floorMod(tick / FRAME_TICKS, FRAME_COUNT);
    }
}
