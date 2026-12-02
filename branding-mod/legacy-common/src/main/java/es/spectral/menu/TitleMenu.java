package es.spectral.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.lwjgl.glfw.GLFW;

import net.minecraft.SharedConstants;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.agent.AgentWidget;
import es.spectral.menu.ui.MenuBall;
import es.spectral.menu.ui.MenuSkin;
import es.spectral.menu.ui.SuiteConfirmScreen;
import es.spectral.menu.ui.SuiteScreen;
import es.spectral.menu.ui.SuiteTheme;

/**
 * Shared controller for the Espectral custom main menu.
 */
public final class TitleMenu {

    private static final ResourceLocation LOGO = Compat.id("espectral-menu", "logo");
    private static final ResourceLocation GLOW = Compat.id("espectral-menu", "glow");
    private static final ResourceLocation SCRIM = Compat.id("espectral-menu", "scrim");

    private static final int BTN_FILL = MenuSkin.BTN_FILL;
    private static final int BTN_FILL_HOT = MenuSkin.BTN_FILL_HOT;
    private static final int MOTE_WHITE = 0xFFF4EEDF;
    private static final int MOTES = 28;
    private static final Component CHEVRON = Compat.literal("\u203A");
    private static final Component DEFAULT_TAGLINE = Compat.translatable("espectral.menu.tagline");

    private static int btnEdgeHot() {
        return (SuiteTheme.accent() & 0xFFFFFF) | 0xCC000000;
    }

    private static long introStartMs = -1;

    private final Minecraft minecraft;
    private final Screen host;

    private final List<Btn> buttons = new ArrayList<>();
    private final List<Btn> icons = new ArrayList<>();
    private int width;
    private int height;
    private Component footer;
    private String taglineSource;
    private Component taglineText;

    private int focused = -1;
    private int lastMouseX = Integer.MIN_VALUE;
    private int lastMouseY = Integer.MIN_VALUE;
    private long lastFrameMs = -1;
    private float parX;
    private float parY;

    public TitleMenu(Minecraft minecraft, Screen host) {
        this.minecraft = minecraft;
        this.host = host;
    }

    private static final class Btn {
        final Component text;
        final Component tooltip;
        final Runnable action;
        int x, y, w, h;
        float hover;

        Btn(Component text, Component tooltip, Runnable action) {
            this.text = text;
            this.tooltip = tooltip;
            this.action = action;
        }

        boolean hit(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    public void init(int width, int height) {
        this.width = width;
        this.height = height;
        MenuBackground.request(minecraft);
        buttons.clear();
        icons.clear();
        footer = Compat.literal("Minecraft " + SharedConstants.getCurrentVersion().getName()
                + " \u00B7 Espectral " + EspectralBrand.modVersion());

        int bw = Math.min(160, Math.max(116, width / 5));
        int bh = 22;
        int gap = 6;
        int bx = Math.max(18, width / 12);
        int total = 4 * bh + 3 * gap;
        int by = (height - total) / 2 + height / 10;

        addButton("espectral.menu.singleplayer", bx, by, bw, bh, new Runnable() {
            @Override
            public void run() {
                Compat.open(minecraft, newScreen("selectWorld"));
            }
        });
        addButton("espectral.menu.multiplayer", bx, by + (bh + gap), bw, bh, new Runnable() {
            @Override
            public void run() {
                Compat.open(minecraft, newScreen("joinMultiplayer"));
            }
        });
        addButton("espectral.menu.options", bx, by + 2 * (bh + gap), bw, bh, new Runnable() {
            @Override
            public void run() {
                Compat.open(minecraft, Compat.optionsScreen(minecraft, host));
            }
        });
        addButton("espectral.menu.suite", bx, by + 3 * (bh + gap), bw, bh, new Runnable() {
            @Override
            public void run() {
                Compat.open(minecraft, new SuiteScreen(host));
            }
        });
        if (focused >= buttons.size()) {
            focused = -1;
        }

        int is = 18;
        int iy = 8;
        int ix = 8;
        addIcon("\u2715", "espectral.menu.quit", ix, iy, is, new Runnable() {
            @Override
            public void run() {
                minecraft.stop();
            }
        });
        addIcon("\u267F", "espectral.menu.accessibility", ix + is + 4, iy, is, new Runnable() {
            @Override
            public void run() {
                Compat.open(minecraft, newScreen("accessibility"));
            }
        });
        addIcon("\uD83D\uDCF7", "espectral.menu.screenshots", ix + 2 * (is + 4), iy, is, new Runnable() {
            @Override
            public void run() {
                openScreenshots();
            }
        });

        addIcon("\u2665", "espectral.menu.support", width - 8 - is, iy, is, new Runnable() {
            @Override
            public void run() {
                Compat.open(minecraft, SuiteConfirmScreen.support(host));
            }
        });
    }

    private void addButton(String key, int x, int y, int w, int h, Runnable action) {
        Btn b = new Btn(Compat.translatable(key), null, action);
        b.x = x; b.y = y; b.w = w; b.h = h;
        buttons.add(b);
    }

    private void addIcon(String glyph, String tooltipKey, int x, int y, int s, Runnable action) {
        Btn b = new Btn(Compat.literal(glyph), Compat.translatable(tooltipKey), action);
        b.x = x; b.y = y; b.w = s; b.h = s;
        icons.add(b);
    }

    private Screen newScreen(String which) {
        return Compat.menuTarget(minecraft, host, which);
    }

    private void openScreenshots() {
        if (minecraft.gameDirectory == null) {
            return;
        }
        Path dir = minecraft.gameDirectory.toPath().resolve("screenshots");
        try {
            Files.createDirectories(dir);
            Compat.openPath(dir);
        } catch (Exception e) {
            LogManager.getLogger("espectral-menu")
                    .warn("Could not open screenshots folder {}", dir, e);
        }
    }

    public void render(Object gfx, Font font, int mouseX, int mouseY, float delta) {
        boolean reduced = ClientConfig.getInstance().reducedMotion();
        long now = Util.getMillis();
        if (introStartMs < 0) {
            introStartMs = now;
        }
        float dt = lastFrameMs < 0 ? 0f : Math.min(0.1f, (now - lastFrameMs) / 1000f);
        lastFrameMs = now;
        float intro = reduced ? Float.MAX_VALUE : (now - introStartMs) / 1000f;

        if (mouseX != lastMouseX || mouseY != lastMouseY) {
            if (lastMouseX != Integer.MIN_VALUE) {
                focused = -1;
            }
            lastMouseX = mouseX;
            lastMouseY = mouseY;
        }

        if (!reduced && width > 0 && height > 0) {
            float tx = clamp01(mouseX / (float) width) * 2f - 1f;
            float ty = clamp01(mouseY / (float) height) * 2f - 1f;
            float k = 1f - (float) Math.exp(-dt * 2.5f);
            parX += (tx - parX) * k;
            parY += (ty - parY) * k;
        } else {
            parX = 0f;
            parY = 0f;
        }

        drawBackground(gfx, now, reduced);
        if (!reduced) {
            drawMotes(gfx, intro, fade(intro, 0.6f, 1.6f));
        }
        drawBrand(gfx, font, intro, reduced);
        drawButtons(gfx, font, mouseX, mouseY, dt, intro);
        drawIcons(gfx, font, mouseX, mouseY, dt, fade(intro, 0.5f, 0.6f));

        float footA = fade(intro, 0.9f, 0.6f);
        if (footA > 0.02f && footer != null) {
            Compat.uiText(gfx, font, footer,
                    width - Compat.textWidth(font, footer) - 8, height - 14,
                    withAlpha(SuiteTheme.TEXT_DIM, footA), false);
        }
    }

    private void drawBackground(Object gfx, long now, boolean reduced) {
        MenuSkin.paintArt(gfx, width, height, now, reduced, parX, parY);
        Compat.uiSprite(gfx, SCRIM, 0, 0, Math.max(1, (int) (width * 0.62f)), height, 0xFFFFFFFF);
        Compat.uiFillGradient(gfx, 0, (int) (height * 0.55f), width, height, 0x00000000, 0xA6000000);
        Compat.uiFillGradient(gfx, 0, 0, width, 36, 0x73000000, 0x00000000);
    }

    private void drawMotes(Object gfx, float t, float alpha) {
        if (alpha <= 0.01f || width <= 0 || height <= 0) {
            return;
        }
        float span = height + 24f;
        for (int i = 0; i < MOTES; i++) {
            float r1 = rnd(i * 3 + 1);
            float r2 = rnd(i * 3 + 2);
            float r3 = rnd(i * 3 + 3);
            float speed = 5f + 9f * r2;
            float life = span / speed;
            float phase = ((t + r3 * life) % life) / life;
            float y = height + 12f - phase * span;
            float x = r1 * width + 7f * (float) Math.sin(t * (0.35f + 0.4f * r3) + i * 1.3f);
            float twinkle = 0.65f + 0.35f * (float) Math.sin(t * (1.4f + r1) + i * 1.7f);
            float a = alpha * (float) Math.sin(phase * Math.PI) * (0.22f + 0.38f * r3) * twinkle;
            if (a <= 0.02f) {
                continue;
            }
            int size = r2 > 0.82f ? 2 : 1;
            Compat.uiPush(gfx, x, y);
            Compat.uiFill(gfx, 0, 0, size, size, withAlpha(r1 > 0.3f ? SuiteTheme.accentBright() : MOTE_WHITE, a));
            Compat.uiPop(gfx);
        }
    }

    private void drawBrand(Object gfx, Font font, float t, boolean reduced) {
        float a = fade(t, 0.15f, 1.0f);
        if (a <= 0.01f) {
            return;
        }
        int logoSize = Math.max(48, Math.min(104, (int) (height / 3.6f)));
        float wordScale = Math.min(3.0f, Math.max(1.6f, width / 420.0f));
        int wordH = (int) (9 * wordScale);
        int blockH = logoSize + 12 + wordH + 9 + 1 + 7 + 9;
        int cx = width - Math.max(32, (int) (width * 0.19f));
        int top = Math.max(40, (int) (height * 0.44f) - blockH / 2);
        int cy = top + logoSize / 2;
        String word = "ESPECTRAL";
        int wpx = (int) (font.width(word) * wordScale);
        int accentRgb = SuiteTheme.accent() & 0xFFFFFF;

        int poolW = (int) (Math.max(wpx, logoSize) * 1.25f);
        int poolH = (int) (blockH * 0.95f);
        int poolCy = top + blockH / 2;
        Compat.uiSprite(gfx, GLOW, cx - poolW, poolCy - poolH, poolW * 2, poolH * 2,
                argb(0.62f * a, 0x040507));

        float rise = (1f - easeOutCubic(a)) * 10f;
        float bob = reduced ? 0f : 2.2f * (float) Math.sin(t * (Math.PI * 2 / 4.8));
        float offX = -parX * 5f;
        float offY = -parY * 3.5f + bob + rise;
        MenuBall ball = MenuBall.get();
        boolean docked = ball.docked();
        if (docked && a > 0.5f) {
            ball.publishDock(host, cx + offX, cy + offY, logoSize / 2f);
        }
        Compat.uiPush(gfx, offX, offY);
        float pulse = reduced ? 0.5f : 0.5f + 0.5f * (float) Math.sin(t * (Math.PI * 2 / 5.5));
        int halo = (int) (logoSize * (0.95f + 0.07f * pulse));
        Compat.uiSprite(gfx, GLOW, cx - halo, cy - halo, halo * 2, halo * 2,
                argb((0.38f + 0.22f * pulse) * a * (docked ? 1f : 0.45f), accentRgb));
        if (docked) {
            Compat.uiSprite(gfx, LOGO, cx - logoSize / 2, cy - logoSize / 2, logoSize, logoSize,
                    argb(a, 0xFFFFFF));
        }
        Compat.uiPop(gfx);

        int wy = cy + logoSize / 2 + 12;
        if (a > 0.02f) {
            Compat.uiTextScaledGradient(gfx, font, word, cx - wpx / 2, wy, wordScale,
                    withAlpha(SuiteTheme.accentGradientLeft(), a),
                    withAlpha(SuiteTheme.accentGradientRight(), a),
                    withAlpha(0xFF6B3FA0, a));
        }

        int dy = wy + wordH + 9;
        int half = Math.max(24, wpx / 3);
        int seg = half / 3;
        Compat.uiFill(gfx, cx - half, dy, cx - half + seg, dy + 1, argb(0.18f * a, accentRgb));
        Compat.uiFill(gfx, cx - half + seg, dy, cx + half - seg, dy + 1, argb(0.55f * a, accentRgb));
        Compat.uiFill(gfx, cx + half - seg, dy, cx + half, dy + 1, argb(0.18f * a, accentRgb));
        float tagA = fade(t, 0.7f, 0.8f);
        if (tagA > 0.02f) {
            Component tag = tagline();
            int tcx = Math.min(cx, width - 8 - Compat.textWidth(font, tag) / 2);
            Compat.uiTextCentered(gfx, font, tag,
                    tcx, dy + 7, withAlpha(0xFFD8D2C4, tagA), true);
        }
    }

    private Component tagline() {
        String custom = ClientConfig.getInstance().tagline();
        if (custom == null) {
            return DEFAULT_TAGLINE;
        }
        if (!custom.equals(taglineSource)) {
            taglineSource = custom;
            taglineText = Compat.literal(custom);
        }
        return taglineText;
    }

    private void drawButtons(Object gfx, Font font, int mouseX, int mouseY, float dt, float intro) {
        float k = 1f - (float) Math.exp(-dt * 14f);
        for (int i = 0; i < buttons.size(); i++) {
            Btn b = buttons.get(i);
            boolean hot = focused >= 0 ? focused == i : b.hit(mouseX, mouseY);
            b.hover += ((hot ? 1f : 0f) - b.hover) * k;
            float h = b.hover;
            float appear = easeOutCubic(fade(intro, 0.35f + 0.08f * i, 0.5f));
            if (appear <= 0.01f) {
                continue;
            }

            Compat.uiPush(gfx, (1f - appear) * -16f, 0f);
            Compat.uiFill(gfx, b.x, b.y, b.x + b.w, b.y + b.h,
                    scaleAlpha(SuiteTheme.lerpArgb(BTN_FILL, BTN_FILL_HOT, h), appear));
            Compat.uiOutline(gfx, b.x, b.y, b.w, b.h,
                    scaleAlpha(SuiteTheme.lerpArgb(SuiteTheme.accentHairline(), btnEdgeHot(), h), appear));
            int bar = Math.round((b.h - 2) * h);
            if (bar > 0) {
                int by = b.y + (b.h - bar) / 2;
                Compat.uiFill(gfx, b.x, by, b.x + 2, by + bar, scaleAlpha(SuiteTheme.accent(), appear));
            }
            if (appear > 0.03f) {
                int textColor = scaleAlpha(SuiteTheme.lerpArgb(SuiteTheme.TEXT, SuiteTheme.accentBright(), h), appear);
                int ty = b.y + (b.h - 9) / 2 + 1;
                Compat.uiText(gfx, font, b.text,
                        b.x + 12 + Math.round(3f * h), ty, textColor, true);
                if (h * appear > 0.03f) {
                    Compat.uiText(gfx, font, CHEVRON, b.x + b.w - 14 + Math.round(3f * (1f - h)), ty,
                            withAlpha(SuiteTheme.accentBright(), h * appear), false);
                }
            }
            Compat.uiPop(gfx);
        }
    }

    private void drawIcons(Object gfx, Font font, int mouseX, int mouseY, float dt, float alpha) {
        if (alpha <= 0.02f) {
            return;
        }
        float k = 1f - (float) Math.exp(-dt * 14f);
        for (Btn b : icons) {
            boolean hot = b.hit(mouseX, mouseY);
            b.hover += ((hot ? 1f : 0f) - b.hover) * k;
            if (b.hover > 0.02f) {
                Compat.uiFill(gfx, b.x, b.y, b.x + b.w, b.y + b.h, argb(0.45f * b.hover * alpha, 0x000000));
                Compat.uiOutline(gfx, b.x, b.y, b.w, b.h, argb(0.5f * b.hover * alpha, SuiteTheme.accent() & 0xFFFFFF));
            }
            int color = scaleAlpha(SuiteTheme.lerpArgb(0xFFC9CDD3, SuiteTheme.accentBright(), b.hover), alpha);
            Compat.uiTextCentered(gfx, font, b.text,
                    b.x + b.w / 2, b.y + (b.h - 9) / 2 + 1, color, true);
            if (hot && b.tooltip != null) {
                Compat.uiTooltip(gfx, font, b.tooltip, mouseX, mouseY);
            }
        }
    }

    public List<AgentWidget> agentWidgets() {
        List<AgentWidget> out = new ArrayList<>(buttons.size() + icons.size());
        for (int i = 0; i < buttons.size(); i++) {
            Btn b = buttons.get(i);
            out.add(new AgentWidget("menu." + i, "button",
                    b.text.getString(), b.x, b.y, b.w, b.h));
        }
        for (int i = 0; i < icons.size(); i++) {
            Btn b = icons.get(i);
            String label = b.tooltip != null ? b.tooltip.getString() : b.text.getString();
            out.add(new AgentWidget("icon." + i, "button",
                    label, b.x, b.y, b.w, b.h));
        }
        return out;
    }

    public boolean mouseClicked(double mx, double my, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        for (Btn b : buttons) {
            if (b.hit(mx, my)) { b.action.run(); return true; }
        }
        for (Btn b : icons) {
            if (b.hit(mx, my)) { b.action.run(); return true; }
        }
        return false;
    }

    public boolean keyPressed(int key, int modifiers) {
        int n = buttons.size();
        if (n == 0) return false;
        switch (key) {
            case GLFW.GLFW_KEY_DOWN:
                focused = focused < 0 ? 0 : (focused + 1) % n;
                return true;
            case GLFW.GLFW_KEY_UP:
                focused = focused < 0 ? n - 1 : (focused + n - 1) % n;
                return true;
            case GLFW.GLFW_KEY_TAB:
                boolean back = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
                focused = focused < 0 ? (back ? n - 1 : 0) : (focused + (back ? n - 1 : 1)) % n;
                return true;
            case GLFW.GLFW_KEY_ENTER:
            case GLFW.GLFW_KEY_KP_ENTER:
            case GLFW.GLFW_KEY_SPACE:
                if (focused >= 0 && focused < n) {
                    buttons.get(focused).action.run();
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    private static float fade(float t, float start, float dur) {
        return clamp01((t - start) / dur);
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

    private static float rnd(int n) {
        int h = n * 0x9E3779B1;
        h ^= h >>> 15;
        h *= 0x85EBCA77;
        h ^= h >>> 13;
        return (h & 0xFFFFFF) / 16777216f;
    }
}
