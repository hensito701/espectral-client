package es.spectral.menu.mixin;

import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.FogParameters;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.level.material.FogType;

import es.spectral.menu.ClearWaterEngine;

/** 1.21.2-1.21.5 water fog push via FogRenderer#setupFog. */
@Mixin(FogRenderer.class)
public abstract class WaterFogMixin {

    @Inject(
            method = "setupFog(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/FogRenderer$FogMode;Lorg/joml/Vector4f;FZF)Lnet/minecraft/client/renderer/FogParameters;",
            at = @At("RETURN"),
            cancellable = true
    )
    private static void espectral$pushWaterFogFar(Camera camera, FogRenderer.FogMode fogMode,
            Vector4f fogColor, float renderDistance, boolean isFoggy, float partialTick,
            CallbackInfoReturnable<FogParameters> cir) {
        if (!ClearWaterEngine.getInstance().isEnabled()) return;
        if (camera == null || camera.getFluidInCamera() != FogType.WATER) return;
        FogParameters prev = cir.getReturnValue();
        if (prev == null) return;
        cir.setReturnValue(new FogParameters(
                ClearWaterEngine.WATER_FOG_START, ClearWaterEngine.WATER_FOG_END,
                prev.shape(), prev.red(), prev.green(), prev.blue(), prev.alpha()));
    }
}
