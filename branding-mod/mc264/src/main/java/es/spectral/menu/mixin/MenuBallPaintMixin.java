package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.ui.MenuBall;

/** 26.4 menu ball paint hook (1-arg {@code extractRenderState}). */
@Mixin(Screen.class)
public abstract class MenuBallPaintMixin {

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At("TAIL")
    )
    private void espectral$paintMenuBall(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        MenuBall.get().paint(gfx, (Screen) (Object) this);
    }
}
