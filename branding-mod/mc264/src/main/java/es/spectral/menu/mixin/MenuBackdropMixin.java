package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.ui.MenuSkin;

/**
 * 26.4: out-of-world menus show the Espectral menu art instead of vanilla's
 * panorama + blur + dirt overlay ({@code extractPanorama} dropped its float arg).
 */
@Mixin(Screen.class)
public abstract class MenuBackdropMixin {

    @Inject(method = "extractPanorama(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", at = @At("HEAD"), cancellable = true)
    private void espectral$menuArt(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        if (!MenuSkin.outOfWorld()) {
            return;
        }
        Screen screen = (Screen) (Object) this;
        MenuSkin.paintBackdrop(gfx, screen.width, screen.height);
        ci.cancel();
    }

    /** The art stays sharp, like on the title screen (blur would smear it).
     *  In Liquid Glass mode, Suite screens also skip vanilla's full-screen blur
     *  so the world stays sharp outside and only the glass panel refracts/blurs. */
    @Inject(method = "extractBlurredBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", at = @At("HEAD"), cancellable = true)
    private void espectral$noBlurOverArt(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        Object self = this;
        boolean liquidSuite = es.spectral.menu.HudTheme.current().isLiquidGlass()
                && (self instanceof es.spectral.menu.ui.SuiteScreen
                        || self instanceof es.spectral.menu.ui.SuiteSheet
                        || self instanceof es.spectral.menu.ui.SuiteConfirmScreen
                        || self.getClass().getSimpleName().equals("HudEditScreen"));
        if (MenuSkin.consumeBackdrop() || liquidSuite) {
            ci.cancel();
        }
    }

    @Inject(method = "extractMenuBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIII)V", at = @At("HEAD"), cancellable = true)
    private void espectral$menuDim(GuiGraphicsExtractor gfx, int x, int y, int width, int height, CallbackInfo ci) {
        if (MenuSkin.outOfWorld()) {
            MenuSkin.paintMenuDim(gfx, x, y, width, height);
            ci.cancel();
        } else if (es.spectral.menu.HudTheme.current().isLiquidGlass() && MenuSkin.skinWidgets()) {
            es.spectral.menu.Compat.uiFill(gfx, x, y, x + width, y + height, 0x1F000000);
            ci.cancel();
        }
    }
}
