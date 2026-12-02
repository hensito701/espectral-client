package es.spectral.menu.cosmetics.render;

import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;

import es.spectral.menu.cosmetics.Cosmetics;
import es.spectral.menu.cosmetics.Loadout;

/** Per-player elytra skins resolved directly from AbstractClientPlayer (1.15.2 / 1.16.5). */
public final class CosmeticElytra {

    private CosmeticElytra() {}

    public static ResourceLocation skinFor(LivingEntity entity) {
        if (!(entity instanceof AbstractClientPlayer)) return null;
        AbstractClientPlayer player = (AbstractClientPlayer) entity;
        Minecraft mc = Minecraft.getInstance();
        boolean invisibleToViewer = mc != null && mc.player != null && player.isInvisibleTo(mc.player);
        if (player.isInvisible() || invisibleToViewer || player.isSpectator()) return null;
        UUID uuid = player.getUUID();
        if (uuid == null) return null;
        Loadout loadout = WearerSims.loadoutFor(uuid);
        if (loadout == null) return null;
        String id = loadout.elitros();
        if (id == null) return null;
        boolean still = Cosmetics.reducedMotion();
        switch (id) {
            case "elitros_vidriera": return CosmeticTextures.ELYTRA_VIDRIERA;
            case "elitros_nebulosa":
                return CosmeticTextures.animatedFrame(CosmeticTextures.ELYTRA_NEBULOSA, player.tickCount, still);
            case "elitros_ceniza":
                return CosmeticTextures.animatedFrame(CosmeticTextures.ELYTRA_CENIZA, player.tickCount, still);
            default:
                return null;
        }
    }
}
