package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.MouseHandler;

/** 26.4 removed {@code MouseHandler.xpos()} and {@code ypos()} getters. */
@Mixin(MouseHandler.class)
public interface MouseHandlerPosAccessor {

    @Accessor("xpos")
    double espectral$xpos();

    @Accessor("ypos")
    double espectral$ypos();
}
