package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.components.AbstractSliderButton;

@Mixin(AbstractSliderButton.class)
public interface SliderValueAccess {

    @Accessor("value")
    double espectral$value();
}
