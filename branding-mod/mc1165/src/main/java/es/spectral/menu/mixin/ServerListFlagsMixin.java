package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;

import es.spectral.menu.geoip.RowExtras;
import es.spectral.menu.geoip.RowExtrasLayout;

@Mixin(ServerSelectionList.OnlineServerEntry.class)
public abstract class ServerListFlagsMixin {

    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private ServerData serverData;

    private final RowExtrasLayout espectral$layout = new RowExtrasLayout();

    @Inject(method = "render", at = @At("TAIL"))
    private void espectral$renderExtras(PoseStack poseStack, int index, int top, int left,
            int width, int height, int mouseX, int mouseY, boolean hovered, float delta, CallbackInfo ci) {
        if (this.minecraft == null || this.serverData == null) return;
        RowExtras.render(poseStack, this.minecraft.font, espectral$layout, this.serverData,
                left, top, left + width, mouseX, mouseY);
    }
}
