package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.KeyboardHandler;

/** 1.21-1.21.8 keyboard invoker (primitive GLFW arguments). */
@Mixin(KeyboardHandler.class)
public interface KeyboardHandlerInvoker {

    @Invoker("keyPress")
    void espectral$keyPress(long window, int key, int scancode, int action, int modifiers);

    @Invoker("charTyped")
    void espectral$charTyped(long window, int codePoint, int modifiers);
}
