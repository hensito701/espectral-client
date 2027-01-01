package es.spectral.menu.ui;

import java.util.ArrayList;
import java.util.List;

import es.spectral.menu.Compat;
import es.spectral.menu.EspectralBrand;
import es.spectral.menu.HudTheme;
import net.minecraft.client.gui.Font;

/**
 * Shared dark-glass backdrop painter for Suite screens.
 */
public final class SuitePainter {

    private SuitePainter() {}

    private static final int LINE_H = 10;

    public static void paintTitle(Object gfx, int width, int height, Font font) {
        if (gfx == null || font == null) return;
        int bandH = SuiteTheme.ACTION_Y + 20 + 8;
        if (height < bandH + 40) return;
        if (HudTheme.current().isLiquidGlass()) {
            Compat.uiLiquidGlass(gfx, 0, 0, width, bandH, 0, 0x420E1420, 0.36f, 12.0f, 3.0f, 0x80FFFFFF);
        } else {
            Compat.uiFill(gfx, 0, 0, width, bandH, SuiteTheme.PANEL);
        }
        Compat.uiFill(gfx, 0, bandH, width, bandH + 1, SuiteTheme.accentHairline());
        Compat.uiTextGradient(gfx, font,
                Compat.translatable("espectral.suite.title"),
                8, SuiteTheme.ACTION_Y + 1,
                SuiteTheme.accentGradientLeft(), SuiteTheme.accentGradientRight(), false);
        String version = EspectralBrand.modVersion();
        if (version != null && !version.trim().isEmpty()) {
            Compat.uiText(gfx, font, Compat.literal("v" + version.trim()),
                    8, SuiteTheme.ACTION_Y + 12, SuiteTheme.TEXT_DIM, false);
        }
    }

    public static void paintSuite(Object gfx, SuiteScreen screen, int width, int height, Font font) {
        if (gfx == null || font == null) return;
        paintPanel(gfx, width, height);
    }

    public static void paintSheet(Object gfx, int width, int height) {
        paintPanel(gfx, width, height);
    }

    public static void paintConfirm(Object gfx, SuiteConfirmScreen screen, int width, int height, Font font) {
        if (gfx == null || font == null || screen == null) return;
        int cw = SuiteConfirmScreen.panelWidth(width);
        int ch = SuiteConfirmScreen.PANEL_H;
        int cx = (width - cw) / 2;
        int cy = (height - ch) / 2;
        if (HudTheme.current().isLiquidGlass()) {
            Compat.uiFill(gfx, 0, 0, width, height, 0x1A080A0C);
            Compat.uiLiquidGlass(gfx, cx, cy, cw, ch, 14, 0x4C0D131E, 0.34f, 16.0f, 3.8f, 0x99FFFFFF);
        } else {
            Compat.uiFill(gfx, 0, 0, width, height, SuiteTheme.SCRIM);
            Compat.uiFill(gfx, cx, cy, cx + cw, cy + ch, SuiteTheme.PANEL);
            Compat.uiOutline(gfx, cx, cy, cw, ch, SuiteTheme.panelEdge());
        }
        Compat.uiTextCenteredGradient(gfx, font, screen.getTitleText(), width / 2, cy + 14,
                SuiteTheme.accentGradientLeft(), SuiteTheme.accentGradientRight(), false);
        int my = cy + 34;
        for (String line : screen.getMessageLines()) {
            Compat.uiTextCentered(gfx, font, Compat.literal(line), width / 2, my,
                    SuiteTheme.TEXT, false);
            my += LINE_H;
        }
    }

    public static List<String> wrap(String text, Font font, int maxW) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty() || font == null || maxW <= 0) {
            out.add(text == null ? "" : text);
            return out;
        }
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            String candidate = line.length() == 0 ? word : line + " " + word;
            if (font.width(candidate) <= maxW || line.length() == 0) {
                line.setLength(0);
                line.append(candidate);
            } else {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (line.length() > 0) {
            out.add(line.toString());
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    private static void paintPanel(Object gfx, int width, int height) {
        int pw = SuiteTheme.panelWidth(width);
        int px = SuiteTheme.panelX(width);
        int top = SuiteTheme.PANEL_TOP;
        int bottom = height - SuiteTheme.PANEL_TOP;
        if (HudTheme.current().isLiquidGlass()) {
            Compat.uiFill(gfx, 0, 0, width, height, 0x16080A0C);
            Compat.uiLiquidGlass(gfx, px, top, pw, bottom - top, 14, 0x4C0D131E, 0.32f, 17.0f, 4.0f, 0x99FFFFFF);
        } else {
            Compat.uiFill(gfx, 0, 0, width, height, SuiteTheme.SCRIM);
            Compat.uiFill(gfx, px, top, px + pw, bottom, SuiteTheme.PANEL);
            Compat.uiOutline(gfx, px, top, pw, bottom - top, SuiteTheme.panelEdge());
        }
        int headerLine = SuiteTheme.headerBottom() + 2;
        Compat.uiFill(gfx, px + 1, headerLine, px + pw - 1, headerLine + 1,
                SuiteTheme.accentHairline());
        int footerLine = SuiteTheme.footerY(height) - 3;
        Compat.uiFill(gfx, px + 1, footerLine, px + pw - 1, footerLine + 1,
                SuiteTheme.accentHairline());
    }
}
