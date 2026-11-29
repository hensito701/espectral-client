package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.network.Connection;

import es.spectral.menu.ClientConfig;

/**
 * 26.1-26.1.2: forces the tab-list head column on for the {@code tabheads} feature.
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayHeadsMixin {

    @Redirect(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;"
                    + "ILnet/minecraft/world/scores/Scoreboard;"
                    + "Lnet/minecraft/world/scores/Objective;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/Connection;isEncrypted()Z"
            )
    )
    private boolean espectral$forceTabHeads(Connection connection) {
        if (ClientConfig.getInstance().isFeatureEnabled("tabheads")) return true;
        return connection.isEncrypted();
    }
}
