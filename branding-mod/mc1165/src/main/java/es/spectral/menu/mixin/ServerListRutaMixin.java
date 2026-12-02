package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;

import es.spectral.menu.ruta.RutaRouteIcon;

@Mixin(AbstractSelectionList.class)
public abstract class ServerListRutaMixin {

    @Shadow @Final protected Minecraft minecraft;

    @Inject(method = "render", at = @At("TAIL"))
    private void espectral$paintRutaColumn(PoseStack poseStack, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if ((Object) this instanceof ServerSelectionList && this.minecraft != null) {
            RutaRouteIcon.paintColumn(poseStack, this.minecraft.font,
                    (ServerSelectionList) (Object) this, mouseX, mouseY);
        }
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void espectral$clickRutaColumn(double mouseX, double mouseY, int button,
            CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerSelectionList
                && RutaRouteIcon.clickColumn((ServerSelectionList) (Object) this, mouseX, mouseY, button)) {
            cir.setReturnValue(true);
        }
    }
}
