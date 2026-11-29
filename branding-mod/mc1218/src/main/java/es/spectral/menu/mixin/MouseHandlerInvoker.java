package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.MouseHandler;

/** 1.21-1.21.8 mouse invoker (primitive GLFW arguments). */
@Mixin(MouseHandler.class)
public interface MouseHandlerInvoker {

    @Invoker("onPress")
    void espectral$onPress(long window, int button, int action, int modifiers);

    @Invoker("onMove")
    void espectral$onMove(long window, double x, double y);
}
