package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;

import es.spectral.menu.geoip.RowExtras;
import es.spectral.menu.geoip.RowExtrasLayout;

/**
 * 26.4 multiplayer server list extras: {@code extractContent} dropped mouse/delta
 * parameters in favour of {@code gfx.mouseX()} / {@code gfx.mouseY()}.
 */
@Mixin(ServerSelectionList.OnlineServerEntry.class)
public abstract class ServerListFlagsMixin {

    @Unique
    private final RowExtrasLayout espectral$rowExtras = new RowExtrasLayout();

    @Inject(
            method = "extractContent(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Z)V",
            at = @At("TAIL")
    )
    private void espectral$extractRowExtras(GuiGraphicsExtractor gfx, boolean hovered, CallbackInfo ci) {
        ServerSelectionList.OnlineServerEntry self = (ServerSelectionList.OnlineServerEntry) (Object) this;
        ServerData data = self.getServerData();
        Minecraft minecraft = Minecraft.getInstance();
        if (data == null || minecraft == null || minecraft.font == null) {
            return;
        }
        RowExtras.render(gfx, minecraft.font, espectral$rowExtras, data,
                self.getContentX(), self.getContentY(), self.getContentRight(),
                gfx.mouseX(), gfx.mouseY());
    }
}
