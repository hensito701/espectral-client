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

/** 1.21-1.21.1 screen effect hooks (renderFire and renderWater take Minecraft + PoseStack). */
@Mixin(ScreenEffectRenderer.class)
public abstract class ScreenEffectsMixin {

    @Inject(
            method = "renderFire(Lnet/minecraft/client/Minecraft;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("HEAD")
    )
    private static void espectral$lowerFireHead(Minecraft minecraft, PoseStack poseStack, CallbackInfo ci) {
        if (LowFireEngine.getInstance().isEnabled()) {
            poseStack.pushPose();
            poseStack.translate(0.0f, LowFireEngine.FIRE_Y_OFFSET, 0.0f);
        }
    }

    @Inject(
            method = "renderFire(Lnet/minecraft/client/Minecraft;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("TAIL")
    )
    private static void espectral$lowerFireTail(Minecraft minecraft, PoseStack poseStack, CallbackInfo ci) {
        if (LowFireEngine.getInstance().isEnabled()) {
            poseStack.popPose();
        }
    }

    @Inject(
            method = "renderWater(Lnet/minecraft/client/Minecraft;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void espectral$clearWaterHead(Minecraft minecraft, PoseStack poseStack, CallbackInfo ci) {
        if (ClearWaterEngine.getInstance().isEnabled()) {
            ci.cancel();
        }
    }
}
