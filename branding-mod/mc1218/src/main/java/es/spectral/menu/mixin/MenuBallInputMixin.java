package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;

import es.spectral.menu.ui.MenuBall;

/** 1.21-1.21.8 menu ball mouse hook (primitive GLFW arguments). */
@Mixin(MouseHandler.class)
public abstract class MenuBallInputMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Inject(
            method = "onPress(JIII)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void espectral$menuBall(long window, int button, int action, int modifiers, CallbackInfo ci) {
        if (MenuBall.get().onMouseButton(minecraft, button, action)) {
            ci.cancel();
        }
    }
}
