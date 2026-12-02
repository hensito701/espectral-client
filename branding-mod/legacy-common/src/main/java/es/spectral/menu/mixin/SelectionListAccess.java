package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.gui.components.AbstractSelectionList;

@Mixin(AbstractSelectionList.class)
public interface SelectionListAccess {

    @Accessor("x0")
    int espectral$x0();

    @Accessor("x1")
    int espectral$x1();

    @Accessor("y0")
    int espectral$y0();

    @Accessor("y1")
    int espectral$y1();

    @Invoker("getRowLeft")
    int espectral$getRowLeft();

    @Invoker("getRowTop")
    int espectral$getRowTop(int index);

    @Invoker("getRowBottom")
    int espectral$getRowBottom(int index);
}
