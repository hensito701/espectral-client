package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.MouseHandler;

@Mixin(MouseHandler.class)
public interface MouseHandlerInvoker {

    @Invoker("onPress")
    void espectral$onPress(long window, int button, int action, int mods);

    @Invoker("onMove")
    void espectral$onMove(long window, double xpos, double ypos);
}
