package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.level.material.FogType;

import es.spectral.menu.FogEngine;

/** 1.21-1.21.1 atmospheric fog removal via RenderSystem after FogRenderer#setupFog. */
@Mixin(FogRenderer.class)
public abstract class AtmosphericFogMixin {

    @Inject(
            method = "setupFog(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/FogRenderer$FogMode;FZF)V",
            at = @At("TAIL")
    )
    private static void espectral$pushAtmosphericFogFar(Camera camera, FogRenderer.FogMode fogMode,
            float renderDistance, boolean isFoggy, float partialTick, CallbackInfo ci) {
        if (!FogEngine.isEnabled()) return;
        if (camera == null || camera.getFluidInCamera() != FogType.NONE) return;
        RenderSystem.setShaderFogStart(FogEngine.FAR);
        RenderSystem.setShaderFogEnd(FogEngine.FAR);
    }
}
