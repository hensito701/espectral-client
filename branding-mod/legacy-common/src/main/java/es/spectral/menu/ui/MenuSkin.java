package es.spectral.menu.ui;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.client.gui.screens.inventory.JigsawBlockEditScreen;
import net.minecraft.client.gui.screens.inventory.LecternScreen;
import net.minecraft.client.gui.screens.inventory.SignEditScreen;
import net.minecraft.client.gui.screens.inventory.StructureBlockEditScreen;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.HudTheme;
import es.spectral.menu.MenuBackground;

/**
 * Carries the Espectral dark-glass look into vanilla menus both out of world
 * and in world (while keeping wallpaper art strictly out of world and leaving
 * gameplay container, chat, book, sign, and block-editor screens untouched).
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
    private static final int LG_BTN_FILL = 0x6E0B101A;
    private static final int LG_BTN_FILL_HOT = 0x8A151D2B;
    private static final int LG_BTN_FILL_OFF = 0x4A0B0E14;
    private static final int LG_BTN_RIM = 0x80FFFFFF;
    private static final int LG_BTN_RIM_OFF = 0x38FFFFFF;
    private static final int LG_LIST_GLASS = 0x520B101A;
    private static final int LG_LIST_RIM = 0x44FFFFFF;
    private static final int LG_HANDLE_OFF = 0x808894;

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
        if (minecraft == null) {
            return false;
        }
        Screen screen = Compat.getScreen(minecraft);
        if (screen == null) {
            return false;
        }
        if (screen.getClass().getName().startsWith("es.spectral.")) {
            return HudTheme.current().isLiquidGlass()
                    && (screen instanceof SuiteScreen || screen instanceof SuiteSheet
                            || screen instanceof SuiteConfirmScreen
                            || screen.getClass().getSimpleName().equals("HudEditScreen"));
        }
        return minecraft.level == null || !isGameplayScreen(screen);
    }

    /**
     * Screens where vanilla textures and layouts stay untouched in a world:
     * containers (inventory, chests, furnaces, crafting, trading, etc.), chat
     * (including in-bed chat), signs, books (including lectern), and block
     * editors (command blocks, structure blocks, jigsaw blocks).
     */
    private static boolean isGameplayScreen(Screen screen) {
        return screen instanceof AbstractContainerScreen<?>
                || screen instanceof ChatScreen
                || screen instanceof SignEditScreen
                || screen instanceof BookEditScreen
                || screen instanceof BookViewScreen
                || screen instanceof LecternScreen
                || screen instanceof AbstractCommandBlockEditScreen
                || screen instanceof StructureBlockEditScreen
                || screen instanceof JigsawBlockEditScreen;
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
        if (HudTheme.current().isLiquidGlass()) {
            int w = x1 - x0;
            int h = y1 - y0;
            if (w > 0 && h > 0) {
                Compat.uiLiquidGlass(gfx, x0, y0, w, h, 0, LG_LIST_GLASS, 0.42f, 6.0f, 1.4f, LG_LIST_RIM);
            }
            return;
        }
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
        if (HudTheme.current().isLiquidGlass()) {
            paintLiquidGlassButton(gfx, x, y, w, h, enabled, hover, alpha);
            return;
        }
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

    private static void paintLiquidGlassButton(Object gfx, int x, int y, int w, int h,
            boolean enabled, float hover, float alpha) {
        if (w <= 0 || h <= 0 || alpha <= 0.01f) {
            return;
        }
        int radius = Math.max(4, Math.min(6, h / 3));
        if (!enabled) {
            Compat.uiLiquidGlass(gfx, x, y, w, h, radius,
                    scaleAlpha(LG_BTN_FILL_OFF, alpha),
                    0.42f, 5.0f, 1.0f, scaleAlpha(LG_BTN_RIM_OFF, alpha));
            return;
        }
        int tint = scaleAlpha(SuiteTheme.lerpArgb(LG_BTN_FILL, LG_BTN_FILL_HOT, hover), alpha);
        int rim = scaleAlpha(SuiteTheme.lerpArgb(LG_BTN_RIM, edgeHot(), hover * 0.65f), alpha);
        float blur = 0.44f - 0.08f * hover;
        float refract = 8.0f + 2.5f * hover;
        float dispersion = 1.6f + 0.6f * hover;
        Compat.uiLiquidGlass(gfx, x, y, w, h, radius, tint, blur, refract, dispersion, rim);
        int usable = w - radius * 2;
        int bar = Math.round(usable * hover);
        if (bar >= 2 && h >= 10) {
            int bx = x + (w - bar) / 2;
            Compat.uiFill(gfx, bx, y + h - 2, bx + bar, y + h - 1,
                    scaleAlpha(SuiteTheme.accentBright(), 0.90f * alpha));
        }
    }

    public static void paintSlider(Object gfx, int x, int y, int w, int h, boolean handle,
            boolean enabled, boolean hot, float alpha) {
        if (!handle) {
            paintButton(gfx, x, y, w, h, enabled, hot ? 1f : 0f, alpha);
            return;
        }
        if (HudTheme.current().isLiquidGlass()) {
            int radius = Math.max(2, Math.min(3, w / 2));
            int accentRgb = (enabled ? (hot ? SuiteTheme.accentBright() : SuiteTheme.accent()) : LG_HANDLE_OFF) & 0xFFFFFF;
            int tint = argb((enabled ? (hot ? 0.78f : 0.62f) : 0.40f) * alpha, accentRgb);
            int rim = scaleAlpha(enabled ? (hot ? 0xE6FFFFFF : 0xB8FFFFFF) : LG_BTN_RIM_OFF, alpha);
            Compat.uiLiquidGlass(gfx, x, y, w, h, radius, tint, 0.22f, 4.0f, 0.8f, rim);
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
