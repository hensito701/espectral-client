package es.spectral.menu;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Positions for the draggable HUD overlay blocks (Java 8 port). */
public final class HudLayout {

    public static final List<String> OVERLAY_IDS = Collections.unmodifiableList(
            Arrays.asList("fpsping", "coords", "healthstatus", "armorstatus", "potionstatus", "mediahud"));

    public static final int PAD = 3;
    public static final int LINE_PITCH = 10;

    private HudLayout() {}

    public static boolean isOverlay(String id) {
        return OVERLAY_IDS.contains(id);
    }

    public static int[] defaultPos(String id, int guiWidth, int guiHeight, int blockWidth, int blockHeight) {
        if ("potionstatus".equals(id)) {
            return new int[] { Math.max(0, guiWidth - blockWidth - 4), 4 };
        }
        return new int[] { 4, 4 + stackOffset(id) };
    }

    private static int stackOffset(String id) {
        if ("coords".equals(id)) return 14;
        if ("healthstatus".equals(id)) return 28;
        if ("armorstatus".equals(id)) return 42;
        if ("mediahud".equals(id)) return 128;
        return 0;
    }

    public static int[] pos(String id, int guiWidth, int guiHeight, int blockWidth, int blockHeight) {
        int[] stored = ClientConfig.getInstance().getFeaturePos(id);
        if (stored != null) {
            return clamp(id, stored[0], stored[1], guiWidth, guiHeight, blockWidth, blockHeight);
        }
        return defaultPos(id, guiWidth, guiHeight, blockWidth, blockHeight);
    }

    public static int[] clamp(String id, int x, int y, int guiWidth, int guiHeight, int blockWidth, int blockHeight) {
        int maxX = Math.max(0, guiWidth - blockWidth);
        int maxY = Math.max(0, guiHeight - blockHeight);
        return new int[] {
            Math.max(0, Math.min(x, maxX)),
            Math.max(0, Math.min(y, maxY)),
        };
    }

    public static void setPos(String id, int x, int y, int guiWidth, int guiHeight, int blockWidth, int blockHeight) {
        int[] c = clamp(id, x, y, guiWidth, guiHeight, blockWidth, blockHeight);
        ClientConfig.getInstance().setFeaturePos(id, c[0], c[1]);
    }

    public static void resetPos(String id) {
        ClientConfig.getInstance().clearFeaturePos(id);
    }

    public static void resetAll() {
        for (String id : OVERLAY_IDS) {
            ClientConfig.getInstance().clearFeaturePos(id);
        }
    }
}
