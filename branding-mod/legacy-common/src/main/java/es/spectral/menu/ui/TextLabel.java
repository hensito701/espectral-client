package es.spectral.menu.ui;

import es.spectral.menu.Compat;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Lightweight text label drawn by {@code BaseSuiteScreen} (replaces modern
 * {@code StringWidget} on 1.15.2 / 1.16.5).
 */
public final class TextLabel {

    public final int x;
    public final int y;
    public final int width;
    public final int height;
    public final boolean centered;
    public boolean visible = true;
    private Component message;

    public TextLabel(int x, int y, int width, int height, Component message, boolean centered) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.message = message == null ? Compat.empty() : message;
        this.centered = centered;
    }

    public Component getMessage() {
        return message;
    }

    public void setMessage(Component message) {
        this.message = message == null ? Compat.empty() : message;
    }

    public void paint(Object gfx, Font font) {
        if (!visible || message == null || font == null) {
            return;
        }
        int ty = y + Math.max(0, (height - 9) / 2);
        if (centered) {
            Compat.uiTextCentered(gfx, font, message, x + width / 2, ty, SuiteTheme.TEXT, true);
        } else {
            Compat.uiText(gfx, font, message, x, ty, SuiteTheme.TEXT, true);
        }
    }
}
