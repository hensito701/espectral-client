package es.spectral.menu.agent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;

import es.spectral.menu.mixin.MouseHandlerPosAccessor;

/**
 * 26.4 input plumbing: SDL3 entry points are public (like 26.3), {@code KeyEvent}
 * adds a {@code repeat} flag, and {@code MouseHandler}'s {@code xpos}/{@code ypos}
 * getters were removed so we read them via {@link MouseHandlerPosAccessor}.
 */
public final class AgentInputCompat {

    private AgentInputCompat() {}

    public static void moveMouse(Minecraft minecraft, double windowX, double windowY) {
        if (minecraft == null || minecraft.mouseHandler == null) return;
        MouseHandlerPosAccessor pos = (MouseHandlerPosAccessor) (Object) minecraft.mouseHandler;
        double prevX = pos.espectral$xpos();
        double prevY = pos.espectral$ypos();
        minecraft.mouseHandler.onMove(windowHandle(minecraft), windowX, windowY,
                windowX - prevX, windowY - prevY);
    }

    public static void mouseButton(Minecraft minecraft, int button, int action) {
        if (minecraft == null || minecraft.mouseHandler == null) return;
        minecraft.mouseHandler.onButton(windowHandle(minecraft),
                new MouseButtonInfo(button, 0), action);
    }

    public static void key(Minecraft minecraft, int key, int action, int modifiers) {
        if (minecraft == null || minecraft.keyboardHandler == null) return;
        // 26.4 KeyEvent(key = scancode, keycode = SDL keycode, modifiers, repeat).
        minecraft.keyboardHandler.keyPress(windowHandle(minecraft),
                action, new KeyEvent(key, keycodeOf(key), modifiers, false));
    }

    public static void charTyped(Minecraft minecraft, int codePoint) {
        if (minecraft == null || minecraft.keyboardHandler == null) return;
        minecraft.keyboardHandler.charTyped(windowHandle(minecraft),
                new CharacterEvent(codePoint));
    }

    /** SDL keycode for a scancode (0 when unknown; screens don't need it). */
    private static int keycodeOf(int scancode) {
        try {
            return org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyFromScancode(scancode, (short) 0, false);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long windowHandle(Minecraft minecraft) {
        return minecraft.getWindow() != null ? minecraft.getWindow().handle() : 0L;
    }
}
