package es.spectral.menu.ui;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.MenuBackground;

/**
 * Carries the Espectral main-menu look into out-of-world vanilla menus.
 */
public final class MenuSkin {

    public static final int BASE = 0xFF0B0D10;
    public static final int BTN_FILL = 0x8C090B0E;
    public static final int BTN_FILL_HOT = 0xC8151A21;
    private static final int BTN_FILL_OFF = 0x59090B0E;
    private static final int BTN_EDGE_OFF = 0x1FFFFFFF;
    private static final int LIST_GLASS = 0x9E07090C;
    public static final int SELECT_FILL = 0xB8050608;
    private static final int MENU_DIM = 0x4D000000;

    private static boolean backdropPainted;
    private static long lastArtPaintMs;
    private static final long RELEASE_AFTER_MS = 1000L;

    private MenuSkin() {}

    public static boolean outOfWorld() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.level == null;
    }

    public static boolean skinWidgets() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level != null) {
            return false;
        }
        Screen screen = Compat.getScreen(minecraft);
        return screen != null && !screen.getClass().getName().startsWith("es.spectral.");
    }

    public static void onClientTick(Minecraft minecraft) {
        if (minecraft != null && minecraft.level != null
                && Util.getMillis() - lastArtPaintMs > RELEASE_AFTER_MS) {
            MenuBackground.releaseIfHeld();
        }
    }

    public static void paintArt(Object gfx, int width, int height, long now, boolean reduced,
            float parX, float parY) {
        lastArtPaintMs = now;
        MenuBackground.request(Minecraft.getInstance());
        Compat.uiFill(gfx, 0, 0, width, height, BASE);
        if (!MenuBackground.ready() || MenuBackground.width() <= 0 || MenuBackground.height() <= 0) {
            Compat.uiFillGradient(gfx, 0, 0, width, height, 0x00000000, 0x66000000);
            return;
        }
        float bw = MenuBackground.width();
        float bh = MenuBackground.height();
        float t = reduced ? 0f : (now - MenuBackground.readyAtMs()) / 1000f;
        float zoom = 1.08f + 0.03f * (float) Math.sin(t * (Math.PI * 2 / 28.0));
        float scale = Math.max(width / bw, height / bh) * zoom;
        float uw = Math.min(1f, width / scale / bw);
        float vh = Math.min(1f, height / scale / bh);
        float px = clamp01(0.5f + 0.32f * (float) Math.sin(t * (Math.PI * 2 / 40.0)) + 0.14f * parX);
        float py = clamp01(0.5f + 0.32f * (float) Math.cos(t * (Math.PI * 2 / 52.0)) + 0.14f * parY);
        float u0 = (1f - uw) * px;
        float v0 = (1f - vh) * py;
        Compat.uiBlitUv(gfx, MenuBackground.texture(), 0, 0, width, height, u0, v0, u0 + uw, v0 + vh);
        float reveal = reduced ? 1f
                : easeOutCubic(clamp01(((now - MenuBackground.readyAtMs()) / 1000f) / 0.9f));
        if (reveal < 1f) {
            Compat.uiFill(gfx, 0, 0, width, height, withAlpha(BASE, 1f - reveal));
        }
    }

    public static void paintBackdrop(Object gfx, int width, int height) {
        paintArt(gfx, width, height, Util.getMillis(), ClientConfig.getInstance().reducedMotion(), 0f, 0f);
        Compat.uiFillGradient(gfx, 0, 0, width, 40, 0x8C000000, 0x00000000);
        Compat.uiFillGradient(gfx, 0, Math.max(0, height - 72), width, height, 0x00000000, 0xA6000000);
        backdropPainted = true;
    }

    public static boolean consumeBackdrop() {
        boolean painted = backdropPainted;
        backdropPainted = false;
        return painted;
    }

    public static void paintMenuDim(Object gfx, int x, int y, int w, int h) {
        Compat.uiFill(gfx, x, y, x + w, y + h, MENU_DIM);
    }

    public static void paintListGlass(Object gfx, int x0, int y0, int x1, int y1) {
        Compat.uiFill(gfx, x0, y0, x1, y1, LIST_GLASS);
    }

    public static void paintListEdges(Object gfx, int x0, int top, int x1, int bottom) {
        hairline(gfx, x0, top - 1, x1);
        hairline(gfx, x0, bottom, x1);
    }

    public static int selectionOutline(int vanillaColor) {
        return vanillaColor == -1 ? (SuiteTheme.accent() | 0xFF000000) : SuiteTheme.panelEdge();
    }

    private static void hairline(Object gfx, int x0, int y, int x1) {
        int rgb = SuiteTheme.accent() & 0xFFFFFF;
        int seg = Math.max(1, (x1 - x0) / 5);
        Compat.uiFill(gfx, x0, y, x0 + seg, y + 1, argb(0.18f, rgb));
        Compat.uiFill(gfx, x0 + seg, y, x1 - seg, y + 1, argb(0.5f, rgb));
        Compat.uiFill(gfx, x1 - seg, y, x1, y + 1, argb(0.18f, rgb));
    }

    public static float easeHover(float current, boolean hot, float dt) {
        float k = 1f - (float) Math.exp(-dt * 14f);
        return current + ((hot ? 1f : 0f) - current) * k;
    }

    public static void paintButton(Object gfx, int x, int y, int w, int h, boolean enabled,
            float hover, float alpha) {
        if (!enabled) {
            Compat.uiFill(gfx, x, y, x + w, y + h, scaleAlpha(BTN_FILL_OFF, alpha));
            Compat.uiOutline(gfx, x, y, w, h, scaleAlpha(BTN_EDGE_OFF, alpha));
            return;
        }
        Compat.uiFill(gfx, x, y, x + w, y + h,
                scaleAlpha(SuiteTheme.lerpArgb(BTN_FILL, BTN_FILL_HOT, hover), alpha));
        Compat.uiOutline(gfx, x, y, w, h,
                scaleAlpha(SuiteTheme.lerpArgb(SuiteTheme.accentHairline(), edgeHot(), hover), alpha));
        int bar = Math.round((h - 2) * hover);
        if (bar > 0) {
            int by = y + (h - bar) / 2;
            Compat.uiFill(gfx, x, by, x + 2, by + bar, scaleAlpha(SuiteTheme.accent(), alpha));
        }
    }

    public static void paintSlider(Object gfx, int x, int y, int w, int h, boolean handle,
            boolean enabled, boolean hot, float alpha) {
        if (!handle) {
            paintButton(gfx, x, y, w, h, enabled, hot ? 1f : 0f, alpha);
            return;
        }
        int rgb = (enabled ? (hot ? SuiteTheme.accentBright() : SuiteTheme.accent()) : 0xFF6A6F78) & 0xFFFFFF;
        Compat.uiFill(gfx, x + 1, y + 1, x + w - 1, y + h - 1, argb(0.85f * alpha, rgb));
        Compat.uiOutline(gfx, x, y, w, h, argb(alpha, 0x050608));
    }

    private static int edgeHot() {
        return (SuiteTheme.accent() & 0xFFFFFF) | 0xCC000000;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float easeOutCubic(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static int argb(float alpha, int rgb) {
        return (Math.round(clamp01(alpha) * 255f) << 24) | (rgb & 0xFFFFFF);
    }

    private static int withAlpha(int argb, float alpha) {
        return argb(alpha, argb);
    }

    private static int scaleAlpha(int argb, float factor) {
        return argb(((argb >>> 24) / 255f) * factor, argb);
    }
}
