package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.ClientPacketListener;

import es.spectral.menu.ClientConfig;

/** 26.4 moved the head-column visibility check from extractRenderState into extractContents. */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayHeadsMixin {

    @Redirect(
            method = "extractContents(Lnet/minecraft/client/gui/GuiGraphicsExtractor;"
                    + "ILnet/minecraft/world/scores/Scoreboard;"
                    + "Lnet/minecraft/world/scores/Objective;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;onlineMode()Z"
            )
    )
    private boolean espectral$forceTabHeads(ClientPacketListener connection) {
        return ClientConfig.getInstance().isFeatureEnabled("tabheads") || connection.onlineMode();
    }
}
