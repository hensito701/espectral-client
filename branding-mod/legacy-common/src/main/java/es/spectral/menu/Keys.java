package es.spectral.menu;

import java.util.Locale;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/** Keyboard platform layer (GLFW keysyms, MC 1.15.2 / 1.16.5). */
public final class Keys {

    private Keys() {}

    public static InputConstants.Type keyboard() {
        return InputConstants.Type.KEYSYM;
    }

    public static boolean isDown(Minecraft minecraft, int code) {
        if (minecraft == null || minecraft.getWindow() == null) return false;
        return InputConstants.isKeyDown(minecraft.getWindow().getWindow(), code);
    }

    public static int forCharacter(int codePoint) {
        String wanted = new String(Character.toChars(codePoint)).toLowerCase(Locale.ROOT);
        for (int code = GLFW.GLFW_KEY_SPACE; code <= GLFW.GLFW_KEY_LAST; code++) {
            String name = GLFW.glfwGetKeyName(code, 0);
            if (name != null && name.toLowerCase(Locale.ROOT).equals(wanted)) return code;
        }
        return -1;
    }

    public static int maxCode() {
        return GLFW.GLFW_KEY_LAST;
    }
}
