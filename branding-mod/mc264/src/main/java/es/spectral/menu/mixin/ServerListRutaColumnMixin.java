package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;

import es.spectral.menu.ruta.RutaRouteIcon;

/**
 * 26.4 Ruta Espectral column hook: adapts to 1-arg {@code extractWidgetRenderState}.
 */
@Mixin(AbstractSelectionList.class)
public abstract class ServerListRutaColumnMixin {

    @Inject(
            method = "extractWidgetRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At("TAIL")
    )
    private void espectral$extractRutaColumn(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        if ((Object) this instanceof ServerSelectionList list) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null || minecraft.font == null) {
                return;
            }
            RutaRouteIcon.paintColumn(gfx, minecraft.font, list, gfx.mouseX(), gfx.mouseY());
        }
    }
}
