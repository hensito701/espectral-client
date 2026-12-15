package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;

import es.spectral.menu.Compat;

/** 26.4 removed the DeltaTracker parameter from Hud#extractRenderState. */
@Mixin(Hud.class)
public abstract class HudOverlayMixin {

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At("TAIL")
    )
    private void espectral$drawHudOverlays(GuiGraphicsExtractor extractor, CallbackInfo ci) {
        Minecraft minecraft = Minecraft.getInstance();
        Compat.drawHudOverlays(minecraft, extractor);
        Compat.drawMediaToast(minecraft, extractor);
        Compat.drawMediaHud(minecraft, extractor);
    }
}
