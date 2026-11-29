package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import es.spectral.menu.Compat;

/**
 * 26.1-26.1.2: HUD extraction lives on {@code Gui#extractRenderState(GuiGraphicsExtractor, DeltaTracker)}
 * (before 26.2 extracted it into {@code Hud}).
 */
@Mixin(Gui.class)
public abstract class HudOverlayMixin {

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;"
                    + "Lnet/minecraft/client/DeltaTracker;)V",
            at = @At("TAIL")
    )
    private void espectral$drawHudOverlays(GuiGraphicsExtractor extractor, DeltaTracker deltaTracker,
            CallbackInfo ci) {
        Compat.drawHudOverlays(Minecraft.getInstance(), extractor);
        Compat.drawMediaToast(Minecraft.getInstance(), extractor);
        Compat.drawMediaHud(Minecraft.getInstance(), extractor);
    }
}
