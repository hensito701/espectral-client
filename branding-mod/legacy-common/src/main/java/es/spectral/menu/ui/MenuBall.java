package es.spectral.menu.ui;

import java.util.Arrays;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceLocation;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.agent.AgentScreenExtras;
import es.spectral.menu.agent.AgentWidget;

/**
 * The title-menu logo physics toy across out-of-world menus.
 */
public final class MenuBall {

    private static final ResourceLocation LOGO = Compat.id("espectral-menu", "logo");

    private static final float STEP = 1f / 240f;
    private static final float MAX_FRAME = 0.1f;
    private static final float GRAVITY = 3.2f;
    private static final float BOUNCE_WALL = 0.6f;
    private static final float BOUNCE_BUTTON = 0.5f;
    private static final float REST_SPEED = 40f;
    private static final float ROLL_DRAG = 1.4f;
    private static final float AIR_SPIN_DRAG = 0.3f;
    private static final float MAX_THROW = 4f;
    private static final float CLICK_SLOP = 3f;
    private static final long THROW_WINDOW_MS = 60L;
    private static final int SAMPLES = 8;

    private static final MenuBall INSTANCE = new MenuBall();

    private Screen dockHost;
    private float dockX;
    private float dockY;
    private float dockR;

    private boolean free;
    private float x;
    private float y;
    private float r;
    private float vx;
    private float vy;
    private float angle;
    private float spin;
    private int width;
    private int height;
    private long lastFrameMs = -1;
    private float accumulator;

    private boolean held;
    private int heldButton;
    private boolean fromDock;
    private float grabDx;
    private float grabDy;
    private float pressX;
    private float pressY;
    private float pointerX;
    private float pointerY;
    private final long[] sampleMs = new long[SAMPLES];
    private final float[] sampleX = new float[SAMPLES];
    private final float[] sampleY = new float[SAMPLES];
    private int samples;
    private int sampleHead;

    private float[] solids = new float[64];
    private int solidCount;
    private Screen paintedFor;
    private int paintedW;
    private int paintedH;
    private float[] painted = new float[0];

    private MenuBall() {}

    public static MenuBall get() {
        return INSTANCE;
    }

    public boolean docked() {
        return !free;
    }

    public void publishDock(Screen host, float cx, float cy, float radius) {
        dockHost = host;
        dockX = cx;
        dockY = cy;
        dockR = radius;
    }

    public void onClientTick(Minecraft minecraft) {
        if (minecraft != null && minecraft.level != null && (free || held)) {
            free = false;
            held = false;
            dockHost = null;
        }
    }

    private static float scaledMouseX(Minecraft minecraft) {
        int sw = Math.max(1, minecraft.getWindow().getScreenWidth());
        return (float) (minecraft.mouseHandler.xpos() * minecraft.getWindow().getGuiScaledWidth() / (double) sw);
    }

    private static float scaledMouseY(Minecraft minecraft) {
        int sh = Math.max(1, minecraft.getWindow().getScreenHeight());
        return (float) (minecraft.mouseHandler.ypos() * minecraft.getWindow().getGuiScaledHeight() / (double) sh);
    }

    public boolean onMouseButton(Minecraft minecraft, int button, int action) {
        if (held) {
            if (action == GLFW.GLFW_RELEASE && button == heldButton) {
                release(minecraft);
                return true;
            }
            return action == GLFW.GLFW_PRESS;
        }
        if (action != GLFW.GLFW_PRESS
                || (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT)
                || minecraft == null || minecraft.level != null) {
            return false;
        }
        Screen screen = Compat.getScreen(minecraft);
        if (screen == null) {
            return false;
        }
        float mx = scaledMouseX(minecraft);
        float my = scaledMouseY(minecraft);
        if (free) {
            if (!inside(mx, my, x, y, r)) {
                return false;
            }
            fromDock = false;
        } else {
            if (screen != dockHost || dockR <= 0f || !inside(mx, my, dockX, dockY, dockR)) {
                return false;
            }
            free = true;
            fromDock = true;
            x = dockX;
            y = dockY;
            r = dockR;
            angle = 0f;
            width = screen.width;
            height = screen.height;
            accumulator = 0f;
        }
        held = true;
        heldButton = button;
        grabDx = x - mx;
        grabDy = y - my;
        pressX = mx;
        pressY = my;
        pointerX = mx;
        pointerY = my;
        vx = 0f;
        vy = 0f;
        samples = 0;
        sample(Util.getMillis(), mx, my);
        return true;
    }

    private void release(Minecraft minecraft) {
        held = false;
        if (ClientConfig.getInstance().reducedMotion()) {
            vx = 0f;
            vy = 0f;
            spin = 0f;
            return;
        }
        float mx = scaledMouseX(minecraft);
        float my = scaledMouseY(minecraft);
        long now = Util.getMillis();
        sample(now, mx, my);
        boolean click = Math.abs(mx - pressX) <= CLICK_SLOP && Math.abs(my - pressY) <= CLICK_SLOP;
        if (fromDock && click) {
            float side = heldButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT ? 1f : -1f;
            vx = side * height * 0.35f;
            vy = -height * 0.55f;
            spin = side * 6f;
            return;
        }
        int newest = (sampleHead + SAMPLES - 1) % SAMPLES;
        int oldest = newest;
        for (int i = 1; i < samples; i++) {
            int idx = (newest - i + SAMPLES) % SAMPLES;
            oldest = idx;
            if (now - sampleMs[idx] >= THROW_WINDOW_MS) {
                break;
            }
        }
        float dt = (sampleMs[newest] - sampleMs[oldest]) / 1000f;
        if (dt > 0.004f && now - sampleMs[oldest] <= THROW_WINDOW_MS * 3) {
            vx = (sampleX[newest] - sampleX[oldest]) / dt;
            vy = (sampleY[newest] - sampleY[oldest]) / dt;
            float max = MAX_THROW * Math.max(1, width);
            float speed = (float) Math.sqrt(vx * vx + vy * vy);
            if (speed > max) {
                vx *= max / speed;
                vy *= max / speed;
            }
        } else {
            vx = 0f;
            vy = 0f;
        }
    }

    private void sample(long now, float mx, float my) {
        sampleMs[sampleHead] = now;
        sampleX[sampleHead] = mx;
        sampleY[sampleHead] = my;
        sampleHead = (sampleHead + 1) % SAMPLES;
        if (samples < SAMPLES) {
            samples++;
        }
    }

    private static boolean inside(float px, float py, float cx, float cy, float radius) {
        float dx = px - cx;
        float dy = py - cy;
        return dx * dx + dy * dy <= radius * radius;
    }

    public void paint(Object gfx, Screen screen) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!free || minecraft == null || minecraft.level != null
                || Compat.getScreen(minecraft) != screen) {
            lastFrameMs = -1;
            return;
        }
        long now = Util.getMillis();
        float dt = lastFrameMs < 0 ? 0f : Math.min(MAX_FRAME, (now - lastFrameMs) / 1000f);
        lastFrameMs = now;
        fit(screen.width, screen.height);
        collectSolids(screen);
        if (held) {
            pointerX = scaledMouseX(minecraft);
            pointerY = scaledMouseY(minecraft);
            sample(now, pointerX, pointerY);
            x = clamp(pointerX + grabDx, r, width - r);
            y = clamp(pointerY + grabDy, r, height - r);
            spin *= (float) Math.exp(-dt * 4f);
            angle += spin * dt;
            accumulator = 0f;
        } else if (ClientConfig.getInstance().reducedMotion()) {
            vx = 0f;
            vy = 0f;
            spin = 0f;
            resolve(false);
        } else {
            accumulator += dt;
            while (accumulator >= STEP) {
                step(STEP);
                accumulator -= STEP;
            }
        }
        Compat.uiNextLayer(gfx);
        Compat.uiPush(gfx, x, y);
        Compat.uiRotate(gfx, angle);
        int size = Math.round(r * 2f);
        Compat.uiSprite(gfx, LOGO, -size / 2, -size / 2, size, size, 0xFFFFFFFF);
        Compat.uiPop(gfx);
    }

    private void fit(int w, int h) {
        if (w <= 0 || h <= 0 || (w == width && h == height)) {
            return;
        }
        if (width > 0 && height > 0) {
            x *= w / (float) width;
            y *= h / (float) height;
        }
        width = w;
        height = h;
        r = Math.min(r, Math.min(w, h) * 0.25f);
        x = clamp(x, r, w - r);
        y = clamp(y, r, h - r);
    }

    private void collectSolids(Screen screen) {
        solidCount = 0;
        List<? extends GuiEventListener> children = screen.children();
        for (int i = 0, n = children.size(); i < n; i++) {
            GuiEventListener child = children.get(i);
            if ((child instanceof AbstractButton || child instanceof AbstractSliderButton)
                    && child instanceof AbstractWidget) {
                AbstractWidget widget = (AbstractWidget) child;
                if (widget.visible) {
                    addSolid(widget.x, widget.y, widget.getWidth(), Compat.widgetHeight(widget));
                }
            }
        }
        if (screen instanceof AgentScreenExtras) {
            AgentScreenExtras extras = (AgentScreenExtras) screen;
            if (screen != paintedFor || screen.width != paintedW || screen.height != paintedH) {
                List<AgentWidget> regions = extras.agentWidgets();
                painted = new float[regions.size() * 4];
                for (int i = 0; i < regions.size(); i++) {
                    AgentWidget w = regions.get(i);
                    painted[i * 4] = w.x();
                    painted[i * 4 + 1] = w.y();
                    painted[i * 4 + 2] = w.w();
                    painted[i * 4 + 3] = w.h();
                }
                paintedFor = screen;
                paintedW = screen.width;
                paintedH = screen.height;
            }
            for (int i = 0; i < painted.length; i += 4) {
                addSolid((int) painted[i], (int) painted[i + 1], (int) painted[i + 2], (int) painted[i + 3]);
            }
        }
    }

    private void addSolid(int sx, int sy, int sw, int sh) {
        if (sw <= 0 || sh <= 0) {
            return;
        }
        if ((solidCount + 1) * 4 > solids.length) {
            solids = Arrays.copyOf(solids, solids.length * 2);
        }
        int i = solidCount * 4;
        solids[i] = sx;
        solids[i + 1] = sy;
        solids[i + 2] = sx + sw;
        solids[i + 3] = sy + sh;
        solidCount++;
    }

    private void step(float dt) {
        vy += GRAVITY * height * dt;
        x += vx * dt;
        y += vy * dt;
        if (resolve(true)) {
            float k = (float) Math.exp(-dt * ROLL_DRAG);
            vx *= k;
            vy *= k;
        } else {
            spin *= (float) Math.exp(-dt * AIR_SPIN_DRAG);
        }
        angle += spin * dt;
        if (angle > Math.PI * 2 || angle < -Math.PI * 2) {
            angle %= (float) (Math.PI * 2);
        }
    }

    private boolean resolve(boolean bounce) {
        boolean touched = false;
        for (int i = 0; i < solidCount; i++) {
            int o = i * 4;
            touched |= hitRect(solids[o], solids[o + 1], solids[o + 2], solids[o + 3], bounce);
        }
        if (x < r) touched |= contact(r - x, 1f, 0f, BOUNCE_WALL, bounce);
        if (x > width - r) touched |= contact(x - (width - r), -1f, 0f, BOUNCE_WALL, bounce);
        if (y < r) touched |= contact(r - y, 0f, 1f, BOUNCE_WALL, bounce);
        if (y > height - r) touched |= contact(y - (height - r), 0f, -1f, BOUNCE_WALL, bounce);
        return touched;
    }

    private boolean hitRect(float x0, float y0, float x1, float y1, boolean bounce) {
        float nx;
        float ny;
        float pen;
        if (x >= x0 && x <= x1 && y >= y0 && y <= y1) {
            float left = x - x0;
            float right = x1 - x;
            float top = y - y0;
            float bottom = y1 - y;
            float min = Math.min(Math.min(left, right), Math.min(top, bottom));
            if (min == top) { nx = 0f; ny = -1f; }
            else if (min == bottom) { nx = 0f; ny = 1f; }
            else if (min == left) { nx = -1f; ny = 0f; }
            else { nx = 1f; ny = 0f; }
            pen = min + r;
        } else {
            float dx = x - clamp(x, x0, x1);
            float dy = y - clamp(y, y0, y1);
            float d2 = dx * dx + dy * dy;
            if (d2 >= r * r) {
                return false;
            }
            float d = (float) Math.sqrt(d2);
            nx = dx / d;
            ny = dy / d;
            pen = r - d;
        }
        return contact(pen, nx, ny, BOUNCE_BUTTON, bounce);
    }

    private boolean contact(float pen, float nx, float ny, float restitution, boolean bounce) {
        x += nx * pen;
        y += ny * pen;
        if (!bounce) {
            return true;
        }
        float vn = vx * nx + vy * ny;
        if (vn < 0f) {
            float out = -vn * restitution;
            if (out < REST_SPEED) {
                out = 0f;
            }
            vx += (out - vn) * nx;
            vy += (out - vn) * ny;
        }
        float tx = -ny;
        float ty = nx;
        float vt = vx * tx + vy * ty;
        float slip = vt - spin * r;
        spin += slip * 0.25f / r;
        vx -= slip * 0.05f * tx;
        vy -= slip * 0.05f * ty;
        return true;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
