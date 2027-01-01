package es.spectral.menu.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiCommandBlock;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenBook;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiEditSign;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.HudTheme;
import es.spectral.menu.MenuBackground;

/**
 * The Espectral dark-glass look carried into vanilla menus both out of world
 * and in world (while keeping wallpaper art strictly out of world and leaving
 * gameplay container, chat, book, sign, and command-block screens untouched).
 */
public final class MenuSkin {

    /** Branded charcoal under the art (and the whole fallback). */
    public static final int BASE = 0xFF0B0D10;
    public static final int BTN_FILL = 0x8C090B0E;
    public static final int BTN_FILL_HOT = 0xC8151A21;
    private static final int BTN_FILL_OFF = 0x59090B0E;
    private static final int BTN_EDGE_OFF = 0x1FFFFFFF;
    private static final int LIST_GLASS = 0x9E07090C;
    /** Liquid Glass fallback tints (already readable without shader blur). */
    private static final int LG_BTN_FILL = 0x9E0B101A;
    private static final int LG_BTN_FILL_HOT = 0xB8151D2B;
    private static final int LG_BTN_FILL_OFF = 0x700B0E14;
    private static final int LG_BTN_RIM = 0x80FFFFFF;
    private static final int LG_BTN_RIM_OFF = 0x38FFFFFF;
    private static final int LG_LIST_GLASS = 0x900B101A;
    private static final int LG_LIST_RIM = 0x44FFFFFF;

    private MenuSkin() {}

    /** True on the menus before/after a world (no world loaded). */
    public static boolean outOfWorld() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc != null && mc.theWorld == null;
    }

    /** True when vanilla widgets on the current screen get the Espectral skin. */
    public static boolean skinWidgets() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return false;
        GuiScreen screen = mc.currentScreen;
        if (screen == null || screen.getClass().getName().startsWith("es.spectral.")) {
            return false;
        }
        return mc.theWorld == null || !isGameplayScreen(screen);
    }

    /** Gameplay / text-entry screens left untouched while in a world (includes GuiSleepMP via GuiChat). */
    private static boolean isGameplayScreen(GuiScreen screen) {
        return screen instanceof GuiContainer
                || screen instanceof GuiChat
                || screen instanceof GuiScreenBook
                || screen instanceof GuiEditSign
                || screen instanceof GuiCommandBlock;
    }

    /**
     * Cover-fit menu art with the slow drift (about ±3% zoom over 28 s,
     * 40 s / 52 s Lissajous pan) plus an optional parallax offset in [-1, 1];
     * the branded charcoal gradient while no pack is ready.
     */
    public static void paintArt(int width, int height, long now, boolean reduced, float parX, float parY) {
        MenuBackground.request(Minecraft.getMinecraft());
        Gfx.fill(0, 0, width, height, BASE);
        if (!MenuBackground.ready()) {
            Gfx.gradientV(0, 0, width, height, 0x00000000, 0x66000000);
            return;
        }
        float bw = MenuBackground.width();
        float bh = MenuBackground.height();
        float t = reduced ? 0f : (now - MenuBackground.readyAtMs()) / 1000f;
        float zoom = 1.08f + 0.03f * (float) Math.sin(t * (Math.PI * 2 / 28.0));
        float scale = Math.max(width / bw, height / bh) * zoom;
        float uw = Math.min(1f, width / scale / bw);
        float vh = Math.min(1f, height / scale / bh);
        float px = Gfx.clamp01(0.5f + 0.32f * (float) Math.sin(t * (Math.PI * 2 / 40.0)) + 0.14f * parX);
        float py = Gfx.clamp01(0.5f + 0.32f * (float) Math.cos(t * (Math.PI * 2 / 52.0)) + 0.14f * parY);
        float u0 = (1f - uw) * px;
        float v0 = (1f - vh) * py;
        MenuBackground.bind();
        Gfx.blitBound(0, 0, width, height, u0, v0, u0 + uw, v0 + vh, 0xFFFFFFFF);
        float reveal = reduced ? 1f
                : Gfx.easeOutCubic(Gfx.clamp01(((now - MenuBackground.readyAtMs()) / 1000f) / 0.9f));
        if (reveal < 1f) {
            Gfx.fill(0, 0, width, height, Gfx.withAlpha(BASE, 1f - reveal));
        }
    }

    /** Replaces the panorama / dirt on out-of-world menus. */
    public static void paintBackdrop(int width, int height) {
        paintArt(width, height, Minecraft.getSystemTime(), ClientConfig.getInstance().reducedMotion(), 0f, 0f);
        Gfx.gradientV(0, 0, width, 40, 0x8C000000, 0x00000000);
        Gfx.gradientV(0, Math.max(0, height - 72), width, height, 0x00000000, 0xA6000000);
    }

    public static void paintListGlass(int x0, int y0, int x1, int y1) {
        if (HudTheme.current().isLiquidGlass()) {
            int w = x1 - x0;
            int h = y1 - y0;
            if (w > 0 && h > 0) {
                Gfx.liquidGlass(x0, y0, w, h, 0, LG_LIST_GLASS, LG_LIST_RIM);
            }
            return;
        }
        Gfx.fill(x0, y0, x1, y1, LIST_GLASS);
    }

    /** Accent hairline fading out at both ends (list top/bottom edges). */
    public static void hairline(int x0, int y, int x1) {
        int rgb = SuiteTheme.accent() & 0xFFFFFF;
        int seg = Math.max(1, (x1 - x0) / 5);
        Gfx.fill(x0, y, x0 + seg, y + 1, Gfx.argb(0.18f, rgb));
        Gfx.fill(x0 + seg, y, x1 - seg, y + 1, Gfx.argb(0.5f, rgb));
        Gfx.fill(x1 - seg, y, x1, y + 1, Gfx.argb(0.18f, rgb));
    }

    /** Eases a hover amount toward its target (same response as the title menu). */
    public static float easeHover(float current, boolean hot, float dt) {
        float k = 1f - (float) Math.exp(-dt * 14f);
        return current + ((hot ? 1f : 0f) - current) * k;
    }

    /**
     * Title-screen glass button: fill and edge blend idle → hot with
     * {@code hover}, the accent bar grows from the centre of the left edge.
     */
    public static void paintButton(int x, int y, int w, int h, boolean enabled, float hover, float alpha) {
        if (HudTheme.current().isLiquidGlass()) {
            paintLiquidGlassButton(x, y, w, h, enabled, hover, alpha);
            return;
        }
        if (!enabled) {
            Gfx.fill(x, y, x + w, y + h, Gfx.scaleAlpha(BTN_FILL_OFF, alpha));
            Gfx.outline(x, y, w, h, Gfx.scaleAlpha(BTN_EDGE_OFF, alpha));
            return;
        }
        Gfx.fill(x, y, x + w, y + h, Gfx.scaleAlpha(SuiteTheme.lerpArgb(BTN_FILL, BTN_FILL_HOT, hover), alpha));
        Gfx.outline(x, y, w, h,
                Gfx.scaleAlpha(SuiteTheme.lerpArgb(SuiteTheme.accentHairline(), edgeHot(), hover), alpha));
        int bar = Math.round((h - 2) * hover);
        if (bar > 0) {
            int by = y + (h - bar) / 2;
            Gfx.fill(x, by, x + 2, by + bar, Gfx.scaleAlpha(SuiteTheme.accent(), alpha));
        }
    }

    private static void paintLiquidGlassButton(int x, int y, int w, int h, boolean enabled, float hover, float alpha) {
        if (w <= 0 || h <= 0 || alpha <= 0.01f) return;
        int radius = Math.max(4, Math.min(6, h / 3));
        if (!enabled) {
            Gfx.liquidGlass(x, y, w, h, radius,
                    Gfx.scaleAlpha(LG_BTN_FILL_OFF, alpha),
                    Gfx.scaleAlpha(LG_BTN_RIM_OFF, alpha));
            return;
        }
        int tint = Gfx.scaleAlpha(SuiteTheme.lerpArgb(LG_BTN_FILL, LG_BTN_FILL_HOT, hover), alpha);
        int rim = Gfx.scaleAlpha(SuiteTheme.lerpArgb(LG_BTN_RIM, edgeHot(), hover * 0.65f), alpha);
        Gfx.liquidGlass(x, y, w, h, radius, tint, rim);
        int usable = w - radius * 2;
        int bar = Math.round(usable * hover);
        if (bar >= 2 && h >= 10) {
            int bx = x + (w - bar) / 2;
            Gfx.fill(bx, y + h - 2, bx + bar, y + h - 1,
                    Gfx.scaleAlpha(SuiteTheme.accentBright(), 0.90f * alpha));
        }
    }

    public static int edgeHot() {
        return (SuiteTheme.accent() & 0xFFFFFF) | 0xCC000000;
    }
}
