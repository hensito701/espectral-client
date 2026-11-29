package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.gui.components.AbstractContainerWidget;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;

import es.spectral.menu.ruta.RutaRouteIcon;

/** 1.21-1.21.8 Ruta column click hook (primitive mouseClicked). */
@Mixin(AbstractContainerWidget.class)
public abstract class ServerListRutaClickMixin {

    @Inject(
            method = "mouseClicked(DDI)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private void espectral$clickRutaColumn(double mouseX, double mouseY, int button,
            CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerSelectionList list
                && RutaRouteIcon.clickColumn(list, mouseX, mouseY, button)) {
            cir.setReturnValue(true);
        }
    }
}
