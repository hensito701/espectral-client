package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FluidState;

import es.spectral.menu.ClearWaterEngine;
import es.spectral.menu.FogEngine;

@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {

    @Inject(method = "setupFog", at = @At("TAIL"))
    private static void espectral$afterSetupFog(Camera camera, FogRenderer.FogMode fogMode,
            float farPlaneDistance, boolean thickFog, CallbackInfo ci) {
        if (camera == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player instanceof LivingEntity
                && mc.player.hasEffect(MobEffects.BLINDNESS)) {
            return;
        }
        FluidState fluid = camera.getFluidInCamera();
        if (fluid.is(FluidTags.WATER)) {
            if (ClearWaterEngine.getInstance().isEnabled()) {
                RenderSystem.fogStart(ClearWaterEngine.WATER_FOG_START);
                RenderSystem.fogEnd(Math.max(farPlaneDistance, ClearWaterEngine.WATER_FOG_END));
            }
            return;
        }
        if (fluid.is(FluidTags.LAVA)) {
            return;
        }
        if (FogEngine.isEnabled()) {
            RenderSystem.fogStart(FogEngine.FAR * 0.75F);
            RenderSystem.fogEnd(FogEngine.FAR);
        }
    }
}
