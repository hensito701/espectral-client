package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;

import es.spectral.menu.geoip.RowExtras;
import es.spectral.menu.geoip.RowExtrasLayout;

/** 1.21-1.21.8 server-list ping + country flag hook on OnlineServerEntry.render. */
@Mixin(ServerSelectionList.OnlineServerEntry.class)
public abstract class ServerListFlagsMixin {

    @Unique
    private final RowExtrasLayout espectral$rowExtras = new RowExtrasLayout();

    @Inject(
            method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIIIIIIZF)V",
            at = @At("TAIL")
    )
    private void espectral$drawRowExtras(GuiGraphics gfx, int index, int top, int left,
            int width, int height, int mouseX, int mouseY, boolean hovered, float delta, CallbackInfo ci) {
        ServerSelectionList.OnlineServerEntry self = (ServerSelectionList.OnlineServerEntry) (Object) this;
        ServerData data = self.getServerData();
        Minecraft minecraft = Minecraft.getInstance();
        if (data == null || minecraft == null || minecraft.font == null) {
            return;
        }
        RowExtras.render(gfx, minecraft.font, espectral$rowExtras, data,
                left, top, left + width, mouseX, mouseY);
    }
}
