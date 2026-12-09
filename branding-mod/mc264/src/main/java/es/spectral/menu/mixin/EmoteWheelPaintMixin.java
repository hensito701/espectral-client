package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.ui.EmoteWheelScreen;

/** 26.4 emote wheel paint hook (1-arg {@code extractRenderState}). */
@Mixin(Screen.class)
public abstract class EmoteWheelPaintMixin {

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At("TAIL")
    )
    private void espectral$paintEmoteWheel(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        if ((Object) this instanceof EmoteWheelScreen wheel) {
            Minecraft minecraft = Minecraft.getInstance();
            wheel.paint(gfx, wheel.width, wheel.height, gfx.mouseX(), gfx.mouseY(),
                    minecraft != null ? minecraft.font : null);
        }
    }
}
