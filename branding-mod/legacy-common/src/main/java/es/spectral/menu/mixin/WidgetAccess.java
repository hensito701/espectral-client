package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.components.AbstractWidget;

@Mixin(AbstractWidget.class)
public interface WidgetAccess {

    @Accessor("height")
    int espectral$height();

    @Accessor("alpha")
    float espectral$alpha();
}
