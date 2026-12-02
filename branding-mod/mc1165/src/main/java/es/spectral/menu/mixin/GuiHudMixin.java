package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;

import es.spectral.menu.Compat;

@Mixin(Gui.class)
public abstract class GuiHudMixin {

    @Shadow @Final private Minecraft minecraft;

    @Inject(method = "render", at = @At("TAIL"))
    private void espectral$renderHud(PoseStack poseStack, float partialTicks, CallbackInfo ci) {
        Compat.drawHudOverlays(poseStack, this.minecraft);
    }
}
