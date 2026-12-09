package es.spectral.menu.localserver;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import es.spectral.menu.Compat;
import es.spectral.menu.ui.SuiteTheme;

/**
 * Brand-styled dark-glass button painting for the Singleplayer local server
 * engine toggles ({@code Vanilla} warm amber, {@code BeichenMC} crimson red,
 * {@code Calcite} emerald green).
 *
 * <p>Hooked from {@code ButtonSkinMixin} (both 26.3 and 26.4) so the custom
 * paint works cleanly across Minecraft versions without duplicating widget
 * extraction overrides.
 */
public final class LocalServerButtonStyle {

    private record Entry(String engine, boolean selected, boolean available) {}

    private static final Map<Object, Entry> STYLES = Collections.synchronizedMap(new WeakHashMap<>());

    // BeichenMC crimson palette (#CC1D3B -> #FB4F70)
    private static final int BEICHEN_SEL_TOP    = 0xE2540D20;
    private static final int BEICHEN_SEL_BOT    = 0xEB2A0711;
    private static final int BEICHEN_IDLE_FILL  = 0xA8190A0F;
    private static final int BEICHEN_HOT_FILL   = 0xD63C0E1C;
    private static final int BEICHEN_DIM_FILL   = 0x66140B0E;
    private static final int BEICHEN_SEL_EDGE   = 0xFFFB4F70;
    private static final int BEICHEN_IDLE_EDGE  = 0x8FE11D48;
    private static final int BEICHEN_HOT_EDGE   = 0xEEFB4F70;
    private static final int BEICHEN_DIM_EDGE   = 0x40E11D48;
    private static final int BEICHEN_GLOW       = 0xFFFF7A93;
    private static final int BEICHEN_ACCENT     = 0xFFFB4F70;

    // Calcite emerald green palette (#3C9837 -> #58CF52)
    private static final int CALCITE_SEL_TOP    = 0xE2114217;
    private static final int CALCITE_SEL_BOT    = 0xEB09240C;
    private static final int CALCITE_IDLE_FILL  = 0xA80B170D;
    private static final int CALCITE_HOT_FILL   = 0xD615381A;
    private static final int CALCITE_DIM_FILL   = 0x660B130C;
    private static final int CALCITE_SEL_EDGE   = 0xFF58CF52;
    private static final int CALCITE_IDLE_EDGE  = 0x8F4FAE4A;
    private static final int CALCITE_HOT_EDGE   = 0xEE65D45F;
    private static final int CALCITE_DIM_EDGE   = 0x404FAE4A;
    private static final int CALCITE_GLOW       = 0xFF86EFAC;
    private static final int CALCITE_ACCENT     = 0xFF58CF52;

    // Vanilla warm amber / obsidian glass palette (#D97706 -> #F59E0B)
    private static final int VANILLA_SEL_TOP    = 0xE233210B;
    private static final int VANILLA_SEL_BOT    = 0xEB1A1208;
    private static final int VANILLA_IDLE_FILL  = 0xA40C0E14;
    private static final int VANILLA_HOT_FILL   = 0xD0211A10;
    private static final int VANILLA_DIM_FILL   = 0x660B0D11;
    private static final int VANILLA_SEL_EDGE   = 0xFFF59E0B;
    private static final int VANILLA_IDLE_EDGE  = 0x6B94A3B8;
    private static final int VANILLA_HOT_EDGE   = 0xDCF59E0B;
    private static final int VANILLA_DIM_EDGE   = 0x3394A3B8;
    private static final int VANILLA_GLOW       = 0xFFFBBF24;
    private static final int VANILLA_ACCENT     = 0xFFF59E0B;

    private LocalServerButtonStyle() {}

    public static void register(Object button, String engine, boolean selected, boolean available) {
        if (button != null && engine != null) {
            STYLES.put(button, new Entry(engine, selected, available));
        }
    }

    public static boolean isStyled(Object button) {
        return button != null && STYLES.containsKey(button);
    }

    /**
     * Paints a styled engine toggle button if {@code button} was registered.
     *
     * @return {@code true} if painted (caller should cancel vanilla sprite rendering).
     */
    public static boolean paintIfStyled(
            Object button, Object gfx,
            int x, int y, int w, int h,
            boolean enabled, float hover, float alpha) {
        Entry e = STYLES.get(button);
        if (e == null) {
            return false;
        }
        int selTop, selBot, idleFill, hotFill, dimFill;
        int selEdge, idleEdge, hotEdge, dimEdge;
        int glow, accent;

        if (LocalServerSession.ENGINE_BEICHENMC.equals(e.engine())) {
            selTop = BEICHEN_SEL_TOP;
            selBot = BEICHEN_SEL_BOT;
            idleFill = BEICHEN_IDLE_FILL;
            hotFill = BEICHEN_HOT_FILL;
            dimFill = BEICHEN_DIM_FILL;
            selEdge = BEICHEN_SEL_EDGE;
            idleEdge = BEICHEN_IDLE_EDGE;
            hotEdge = BEICHEN_HOT_EDGE;
            dimEdge = BEICHEN_DIM_EDGE;
            glow = BEICHEN_GLOW;
            accent = BEICHEN_ACCENT;
        } else if (LocalServerSession.ENGINE_CALCITE.equals(e.engine())) {
            selTop = CALCITE_SEL_TOP;
            selBot = CALCITE_SEL_BOT;
            idleFill = CALCITE_IDLE_FILL;
            hotFill = CALCITE_HOT_FILL;
            dimFill = CALCITE_DIM_FILL;
            selEdge = CALCITE_SEL_EDGE;
            idleEdge = CALCITE_IDLE_EDGE;
            hotEdge = CALCITE_HOT_EDGE;
            dimEdge = CALCITE_DIM_EDGE;
            glow = CALCITE_GLOW;
            accent = CALCITE_ACCENT;
        } else {
            selTop = VANILLA_SEL_TOP;
            selBot = VANILLA_SEL_BOT;
            idleFill = VANILLA_IDLE_FILL;
            hotFill = VANILLA_HOT_FILL;
            dimFill = VANILLA_DIM_FILL;
            selEdge = VANILLA_SEL_EDGE;
            idleEdge = VANILLA_IDLE_EDGE;
            hotEdge = VANILLA_HOT_EDGE;
            dimEdge = VANILLA_DIM_EDGE;
            glow = VANILLA_GLOW;
            accent = VANILLA_ACCENT;
        }

        if (!enabled || !e.available()) {
            Compat.uiFill(gfx, x, y, x + w, y + h, scaleAlpha(e.selected() ? idleFill : dimFill, alpha));
            Compat.uiOutline(gfx, x, y, w, h, scaleAlpha(e.selected() ? idleEdge : dimEdge, alpha));
            if (e.selected()) {
                Compat.uiFill(gfx, x + 1, y + 1, x + w - 1, y + 2, scaleAlpha(idleEdge, alpha));
            }
            return true;
        }

        if (e.selected()) {
            // Active pill: rich brand gradient + bright top hairline + crisp 2px left accent bar + glowing border.
            int top = SuiteTheme.lerpArgb(selTop, blendLight(selTop, 0.12f), hover);
            int bot = SuiteTheme.lerpArgb(selBot, blendLight(selBot, 0.10f), hover);
            Compat.uiFillGradient(gfx, x + 1, y + 1, x + w - 1, y + h - 1,
                    scaleAlpha(top, alpha), scaleAlpha(bot, alpha));
            Compat.uiOutline(gfx, x, y, w, h, scaleAlpha(selEdge, alpha));
            // Signature top highlight strip
            Compat.uiFill(gfx, x + 1, y + 1, x + w - 1, y + 2, scaleAlpha(glow, alpha));
            // Left vertical brand indicator pill
            Compat.uiFill(gfx, x + 1, y + 2, x + 3, y + h - 1, scaleAlpha(accent, alpha));
            // Crisp active indicator dot on the left inside the pill
            int dotY = y + (h - 4) / 2;
            Compat.uiFill(gfx, x + 7, dotY, x + 11, dotY + 4, scaleAlpha(glow, alpha));
        } else {
            // Idle / hover pill: tinted dark glass with brand hairline border + left brand hint strip.
            int fill = SuiteTheme.lerpArgb(idleFill, hotFill, hover);
            int edge = SuiteTheme.lerpArgb(idleEdge, hotEdge, hover);
            Compat.uiFill(gfx, x + 1, y + 1, x + w - 1, y + h - 1, scaleAlpha(fill, alpha));
            Compat.uiOutline(gfx, x, y, w, h, scaleAlpha(edge, alpha));
            int barH = Math.max(6, Math.round((h - 4) * (0.45f + 0.55f * hover)));
            int barY = y + (h - barH) / 2;
            Compat.uiFill(gfx, x + 1, barY, x + 3, barY + barH,
                    scaleAlpha(SuiteTheme.lerpArgb(idleEdge, accent, hover), alpha));
        }
        return true;
    }

    private static int blendLight(int argb, float amount) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, Math.round(((argb >>> 16) & 0xFF) + (255 - ((argb >>> 16) & 0xFF)) * amount));
        int g = Math.min(255, Math.round(((argb >>> 8) & 0xFF) + (255 - ((argb >>> 8) & 0xFF)) * amount));
        int b = Math.min(255, Math.round((argb & 0xFF) + (255 - (argb & 0xFF)) * amount));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int scaleAlpha(int argb, float factor) {
        float clamped = factor < 0f ? 0f : (factor > 1f ? 1f : factor);
        int a = Math.round(((argb >>> 24) & 0xFF) * clamped);
        return (a << 24) | (argb & 0xFFFFFF);
    }
}
