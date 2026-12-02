package es.spectral.menu.agent;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;

import es.spectral.menu.mixin.KeyboardHandlerInvoker;
import es.spectral.menu.mixin.MouseHandlerInvoker;

/**
 * Lease-bounded synthetic keyboard and mouse input for agent mode.
 */
public final class AgentInput {

    private static final Map<Integer, Long> HELD_KEYS = new HashMap<>();

    private AgentInput() {}

    public static void pressKey(Minecraft minecraft, int glfwKey, long holdMs) {
        if (minecraft == null || glfwKey == GLFW.GLFW_KEY_F8) return;
        long win = minecraft.getWindow().getWindow();
        ((KeyboardHandlerInvoker) minecraft.keyboardHandler).espectral$keyPress(win, glfwKey, 0, GLFW.GLFW_PRESS, 0);
        if (holdMs > 0) {
            HELD_KEYS.put(glfwKey, System.currentTimeMillis() + Math.min(holdMs, 10_000L));
        } else {
            ((KeyboardHandlerInvoker) minecraft.keyboardHandler).espectral$keyPress(win, glfwKey, 0, GLFW.GLFW_RELEASE, 0);
        }
    }

    public static void clickAt(Minecraft minecraft, double guiX, double guiY, int button) {
        if (minecraft == null) return;
        long win = minecraft.getWindow().getWindow();
        double scale = minecraft.getWindow().getGuiScale();
        double sx = guiX * scale;
        double sy = guiY * scale;
        MouseHandlerInvoker inv = (MouseHandlerInvoker) minecraft.mouseHandler;
        inv.espectral$onMove(win, sx, sy);
        inv.espectral$onPress(win, button, GLFW.GLFW_PRESS, 0);
        inv.espectral$onPress(win, button, GLFW.GLFW_RELEASE, 0);
    }

    public static void tick(Minecraft minecraft, long nowMs) {
        if (minecraft == null || HELD_KEYS.isEmpty()) return;
        long win = minecraft.getWindow().getWindow();
        Iterator<Map.Entry<Integer, Long>> it = HELD_KEYS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Long> e = it.next();
            if (nowMs >= e.getValue()) {
                ((KeyboardHandlerInvoker) minecraft.keyboardHandler)
                        .espectral$keyPress(win, e.getKey(), 0, GLFW.GLFW_RELEASE, 0);
                it.remove();
            }
        }
    }

    public static void releaseAll(Minecraft minecraft) {
        if (minecraft == null || HELD_KEYS.isEmpty()) return;
        long win = minecraft.getWindow().getWindow();
        for (Integer key : HELD_KEYS.keySet()) {
            ((KeyboardHandlerInvoker) minecraft.keyboardHandler)
                    .espectral$keyPress(win, key, 0, GLFW.GLFW_RELEASE, 0);
        }
        HELD_KEYS.clear();
    }
}
