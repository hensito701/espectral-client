package es.spectral.menu.agent;

import net.minecraft.client.Minecraft;

import es.spectral.menu.mixin.KeyboardHandlerInvoker;
import es.spectral.menu.mixin.MouseHandlerInvoker;

/** 1.21-1.21.8 input plumbing (primitive GLFW callback signatures). */
public final class AgentInputCompat {

    private AgentInputCompat() {}

    public static void moveMouse(Minecraft minecraft, double windowX, double windowY) {
        if (minecraft == null || minecraft.mouseHandler == null) return;
        ((MouseHandlerInvoker) (Object) minecraft.mouseHandler)
                .espectral$onMove(windowHandle(minecraft), windowX, windowY);
    }

    public static void mouseButton(Minecraft minecraft, int button, int action) {
        if (minecraft == null || minecraft.mouseHandler == null) return;
        ((MouseHandlerInvoker) (Object) minecraft.mouseHandler)
                .espectral$onPress(windowHandle(minecraft), button, action, 0);
    }

    public static void key(Minecraft minecraft, int key, int action, int modifiers) {
        if (minecraft == null || minecraft.keyboardHandler == null) return;
        ((KeyboardHandlerInvoker) (Object) minecraft.keyboardHandler)
                .espectral$keyPress(windowHandle(minecraft), key, 0, action, modifiers);
    }

    public static void charTyped(Minecraft minecraft, int codePoint) {
        if (minecraft == null || minecraft.keyboardHandler == null) return;
        ((KeyboardHandlerInvoker) (Object) minecraft.keyboardHandler)
                .espectral$charTyped(windowHandle(minecraft), codePoint, 0);
    }

    private static long windowHandle(Minecraft minecraft) {
        return minecraft.getWindow() != null ? minecraft.getWindow().getWindow() : 0L;
    }
}
