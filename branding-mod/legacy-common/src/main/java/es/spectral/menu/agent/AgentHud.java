package es.spectral.menu.agent;

import es.spectral.menu.Compat;
import net.minecraft.client.gui.Font;

/**
 * The paused chip drawn top-left while agent mode is on (Java 8 port).
 */
public final class AgentHud {

    private static final int PAD = 3;
    private static final int BG = 0xCC1A1210;
    private static final int FG = 0xFFFFD479;

    private AgentHud() {}

    public static void render(Object graphics, Font font) {
        if (!AgentRuntime.enabled() || font == null) return;
        String label = AgentPause.indicator();
        if (label == null) return;
        int width = font.width(label) + PAD * 2;
        int height = 9 + PAD * 2;
        Compat.uiFill(graphics, 4, 4, 4 + width, 4 + height, BG);
        Compat.uiText(graphics, font, Compat.literal(label), 4 + PAD, 4 + PAD, FG, true);
    }
}
