package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ScreenEffectRenderer;

import es.spectral.menu.ClearWaterEngine;
import es.spectral.menu.LowFireEngine;

@Mixin(ScreenEffectRenderer.class)
public abstract class ScreenEffectsMixin {

    @Inject(method = "renderFire", at = @At("HEAD"))
    private static void espectral$lowFirePush(Minecraft minecraft, PoseStack poseStack, CallbackInfo ci) {
        if (LowFireEngine.getInstance().isEnabled()) {
            poseStack.pushPose();
            poseStack.translate(0.0D, LowFireEngine.FIRE_Y_OFFSET, 0.0D);
        }
    }

    @Inject(method = "renderFire", at = @At("RETURN"))
    private static void espectral$lowFirePop(Minecraft minecraft, PoseStack poseStack, CallbackInfo ci) {
        if (LowFireEngine.getInstance().isEnabled()) {
            poseStack.popPose();
        }
    }

    @Inject(method = "renderWater", at = @At("HEAD"), cancellable = true)
    private static void espectral$clearWaterOverlay(Minecraft minecraft, PoseStack poseStack, CallbackInfo ci) {
        if (ClearWaterEngine.getInstance().isEnabled()) {
            ci.cancel();
        }
    }
}
