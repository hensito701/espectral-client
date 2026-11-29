package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import es.spectral.menu.ZoomEngine;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;

/** 1.21-1.21.1: GameRenderer#getFov returns double. */
@Mixin(GameRenderer.class)
public abstract class GameRendererFovMixin {

    @Inject(
            method = "getFov(Lnet/minecraft/client/Camera;FZ)D",
            at = @At("RETURN"),
            cancellable = true
    )
    private void espectral$zoomFov(Camera camera, float partialTick, boolean useFovSetting,
            CallbackInfoReturnable<Double> cir) {
        float scale = ZoomEngine.getInstance().fovScale();
        if (scale < 0.999f) {
            cir.setReturnValue(cir.getReturnValueD() * scale);
        }
    }
}
