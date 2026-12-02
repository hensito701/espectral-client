package es.spectral.menu;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Macro execution engine (Java 8 port). */
public final class MacroEngine {

    private static final Logger LOGGER = LogManager.getLogger("espectral-macros");
    private static final MacroEngine INSTANCE = new MacroEngine();

    public static final int MAX_KEYBIND_LENGTH = 32;

    private static final Map<String, String> ALIASES;
    static {
        Map<String, String> m = new HashMap<>();
        m.put(" ", "space");
        m.put("esc", "escape");
        m.put("shift", "left.shift");
        m.put("control", "left.control");
        m.put("ctrl", "left.control");
        m.put("alt", "left.alt");
        m.put("grave", "grave.accent");
        m.put("equals", "equal");
        m.put("lbracket", "left.bracket");
        m.put("rbracket", "right.bracket");
        ALIASES = Collections.unmodifiableMap(m);
    }

    public static final class Conflict {
        private final boolean fromMacro;
        private final Component label;
        public Conflict(boolean fromMacro, Component label) {
            this.fromMacro = fromMacro;
            this.label = label;
        }
        public boolean fromMacro() { return fromMacro; }
        public Component label() { return label; }
    }

    private final Set<Integer> pressedKeys = new HashSet<>();
    private final Set<String> warnedUnparseable = new HashSet<>();

    public static MacroEngine getInstance() { return INSTANCE; }
    private MacroEngine() {}

    public synchronized void onTick(Minecraft minecraft) {
        if (minecraft == null || minecraft.getWindow() == null) return;
        boolean isScreenOpen = Compat.isScreenOpen(minecraft);
        pressedKeys.removeIf(code -> !Keys.isDown(minecraft, code));
        if (isScreenOpen || !ClientConfig.getInstance().isFeatureEnabled("macros")) return;

        List<ClientConfig.MacroConfig> macros = ClientConfig.getInstance().getMacros();
        Set<Integer> newlyPressed = new HashSet<>();
        Set<String> seenIds = new HashSet<>();
        for (ClientConfig.MacroConfig macro : macros) {
            seenIds.add(macro.id);
            int keyCode = keyCode(macro.keybind);
            if (keyCode <= 0) {
                if (warnedUnparseable.add(macro.id)) {
                    LOGGER.warn("Ignoring macro '{}' (id '{}'): unparseable keybind '{}'",
                            macro.name, macro.id, macro.keybind);
                }
                continue;
            }
            warnedUnparseable.remove(macro.id);
            boolean keyDown = Keys.isDown(minecraft, keyCode);
            if (keyDown && !pressedKeys.contains(keyCode) && !newlyPressed.contains(keyCode)) {
                newlyPressed.add(keyCode);
                executeMacro(macro, minecraft);
            }
        }
        warnedUnparseable.retainAll(seenIds);
        pressedKeys.addAll(newlyPressed);
    }

    public static int keyCode(String keybindStr) {
        if (keybindStr == null) return -1;
        String trimmed = keybindStr.trim();
        if (trimmed.isEmpty()) return -1;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("key.keyboard.")) {
            return keyFromName(lower.substring("key.keyboard.".length()));
        }
        if (trimmed.codePointCount(0, trimmed.length()) == 1) {
            int cp = trimmed.codePointAt(0);
            if (cp > 0x7F) {
                int resolved = Keys.forCharacter(cp);
                if (resolved > 0) return resolved;
            }
        }
        return keyFromName(lower);
    }

    private static int keyFromName(String name) {
        if (name == null || name.isEmpty()) return -1;
        if (name.length() > 1 && name.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
            try {
                int code = Integer.parseInt(name);
                return code >= 0 && code <= Keys.maxCode() ? code : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        String normalized = ALIASES.containsKey(name) ? ALIASES.get(name) : name.replace(' ', '.').replace('_', '.');
        if (normalized.startsWith("numpad.") || normalized.startsWith("kp.")) {
            normalized = "keypad." + normalized.substring(normalized.indexOf('.') + 1);
        }
        InputConstants.Key key;
        try {
            key = InputConstants.getKey("key.keyboard." + normalized);
        } catch (RuntimeException e) {
            return -1;
        }
        return key.getType() == Keys.keyboard() && key.getValue() > 0 ? key.getValue() : -1;
    }

    private void executeMacro(ClientConfig.MacroConfig macro, Minecraft minecraft) {
        LOGGER.info("Executing macro: {} ({})", macro.name, macro.id);
        for (ClientConfig.MacroAction action : macro.actions) {
            String text = action.text;
            if (text == null || text.isEmpty()) continue;
            if ("command".equalsIgnoreCase(action.type) || text.startsWith("/")) {
                Compat.sendChat(minecraft, text.startsWith("/") ? text : "/" + text);
            } else {
                Compat.sendChat(minecraft, text);
            }
        }
    }

    public static String keybindFor(int key) {
        if (key <= 0) return "";
        return Keys.keyboard().getOrCreate(key).getName();
    }

    public static Component keyDisplayName(String keybind) {
        int code = keyCode(keybind);
        if (code <= 0) return Compat.text(keybind == null ? "" : keybind);
        return Compat.keyDisplayName(Keys.keyboard().getOrCreate(code));
    }

    public static boolean isReserved(int key) {
        return key == GLFW.GLFW_KEY_ESCAPE || key == GLFW.GLFW_KEY_RIGHT_SHIFT;
    }

    public static Conflict findConflict(String keybind, String ignoreMacroId) {
        int code = keyCode(keybind);
        if (code <= 0) return null;
        String canonical = keybindFor(code);

        ClientConfig config = ClientConfig.getInstance();
        for (ClientConfig.MacroConfig other : config.getMacros()) {
            if (other.id.equals(ignoreMacroId)) continue;
            if (keyCode(other.keybind) != code) continue;
            String name = other.name == null || other.name.trim().isEmpty() ? other.id : other.name;
            return new Conflict(true, Compat.text(name));
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null && minecraft.options.keyMappings != null) {
            for (KeyMapping mapping : minecraft.options.keyMappings) {
                if (mapping == null || mapping.isUnbound()) continue;
                if (!canonical.equals(mapping.saveString())) continue;
                return new Conflict(false, Compat.tr(mapping.getName()));
            }
        }

        for (FeatureRegistry.Feature feature : FeatureRegistry.all()) {
            String suiteKey = feature.keybind();
            if (suiteKey == null || suiteKey.isEmpty()) continue;
            if (keyCode(suiteKey) != code) continue;
            return new Conflict(false, Compat.tr(FeatureRegistry.nameKey(feature.id())));
        }
        return null;
    }
}
