package es.spectral.menu.ui;

import net.minecraft.client.gui.components.Button;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.Compat;

/**
 * Paints the Suite's gear sprite over every settings button.
 */
public final class SuiteGear {

    private static final ResourceLocation GEAR = Compat.id("espectral-menu", "gear");
    private static final int SIZE = 12;

    private SuiteGear() {}

    public static void paintGearOverlays(Object gfx, SuiteScreen screen) {
        if (screen == null) {
            return;
        }
        Compat.uiNextLayer(gfx);
        for (int i = 0; i < screen.gearButtons().size(); i++) {
            Button button = screen.gearButtons().get(i);
            if (button == null || !button.visible) {
                continue;
            }
            int x = button.x + (button.getWidth() - SIZE) / 2;
            int y = button.y + (Compat.widgetHeight(button) - SIZE) / 2;
            int argb = button.active ? 0xFFFFFFFF : 0xFF6B7078;
            if (button.isHovered() || button.isFocused()) {
                argb = SuiteTheme.accentBright();
            }
            Compat.uiSprite(gfx, GEAR, x, y, SIZE, SIZE, argb);
        }
    }

    public static void paintFor(Object gfx, Object screen) {
        if (!(screen instanceof SuiteScreen)) {
            return;
        }
        paintGearOverlays(gfx, (SuiteScreen) screen);
    }
}
