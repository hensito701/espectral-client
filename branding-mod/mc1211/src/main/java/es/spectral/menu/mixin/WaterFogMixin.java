package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.level.material.FogType;

import es.spectral.menu.ClearWaterEngine;

/** 1.21-1.21.1 water fog push via RenderSystem after FogRenderer#setupFog. */
@Mixin(FogRenderer.class)
public abstract class WaterFogMixin {

    @Inject(
            method = "setupFog(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/FogRenderer$FogMode;FZF)V",
            at = @At("TAIL")
    )
    private static void espectral$pushWaterFogFar(Camera camera, FogRenderer.FogMode fogMode,
            float renderDistance, boolean isFoggy, float partialTick, CallbackInfo ci) {
        if (!ClearWaterEngine.getInstance().isEnabled()) return;
        if (camera == null || camera.getFluidInCamera() != FogType.WATER) return;
        RenderSystem.setShaderFogStart(ClearWaterEngine.WATER_FOG_START);
        RenderSystem.setShaderFogEnd(ClearWaterEngine.WATER_FOG_END);
    }
}
