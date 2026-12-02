package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.Compat;
import es.spectral.menu.ui.MenuBall;
import es.spectral.menu.ui.MenuSkin;

@Mixin(Screen.class)
public abstract class ScreenSkinMixin {

    @Shadow public int width;
    @Shadow public int height;

    @Inject(method = "renderDirtBackground", at = @At("HEAD"), cancellable = true)
    private void espectral$skinDirtBackdrop(int vOffset, CallbackInfo ci) {
        if (MenuSkin.outOfWorld()) {
            MenuSkin.paintBackdrop(Compat.GFX, this.width, this.height);
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void espectral$paintMenuBall(int mouseX, int mouseY, float delta, CallbackInfo ci) {
        MenuBall.get().paint(Compat.GFX, (Screen) (Object) this);
    }
}
