package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;

import es.spectral.menu.ZoomEngine;

@Mixin(GameRenderer.class)
public abstract class GameRendererFovMixin {

    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void espectral$applyZoomFov(Camera camera, float partialTicks, boolean useFovSetting,
            CallbackInfoReturnable<Double> cir) {
        if (!useFovSetting) {
            return;
        }
        float scale = ZoomEngine.getInstance().fovScale();
        if (scale < 0.999F) {
            cir.setReturnValue(cir.getReturnValueD() * (double) scale);
        }
    }
}
