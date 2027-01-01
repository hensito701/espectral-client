package es.spectral.menu;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL11;

import com.mojang.blaze3d.audio.Library;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.AccessibilityOptionsScreen;
import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

import es.spectral.menu.agent.AgentHud;
import es.spectral.menu.media.MediaHudCard;
import es.spectral.menu.media.MediaToast;
import es.spectral.menu.mixin.MinecraftAccessor;
import es.spectral.menu.mixin.WidgetAccess;
import es.spectral.menu.ui.HudEditScreen;
import es.spectral.menu.ui.SuiteTheme;

/**
 * 1.15.2 compatibility facade shared by all legacy-common Suite modules.
 */
public final class Compat {

    public static final Object GFX = new Object();

    private Compat() {}

    public static String brandLoader() {
        return "fabric";
    }

    // ------------------------------------------------------------------
    // Identifiers & text components
    // ------------------------------------------------------------------

    public static ResourceLocation id(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }

    public static ResourceLocation tryParseId(String raw) {
        return raw == null ? null : ResourceLocation.tryParse(raw);
    }

    public static Component empty() {
        return new TextComponent("");
    }

    public static Component literal(String text) {
        return new TextComponent(text == null ? "" : text);
    }

    public static Component text(String text) {
        return literal(text);
    }

    public static Component translatable(String key, Object... args) {
        return args == null || args.length == 0
                ? new TranslatableComponent(key)
                : new TranslatableComponent(key, args);
    }

    public static Component tr(String key, Object... args) {
        return translatable(key, args);
    }

    public static Component styled(Component c, ChatFormatting color) {
        if (c == null) return empty();
        Component copy = c.deepCopy();
        if (color != null) {
            copy.setStyle(copy.getStyle().copy().setColor(color));
        }
        return copy;
    }

    public static Component append(Component a, Component b) {
        Component out = a == null ? empty() : a.deepCopy();
        if (b != null) out.append(b.deepCopy());
        return out;
    }

    public static Component badgePrefix(boolean supporter) {
        Component prefix = styled(literal("\u269B"), SuiteTheme.accentFormat());
        if (supporter) {
            prefix.append(styled(literal("\u2605"), ChatFormatting.GOLD));
        }
        prefix.append(styled(literal(" "), ChatFormatting.RESET));
        return prefix;
    }

    public static Component suiteLabel(String translationKey) {
        Component out = styled(literal("\u269B"), SuiteTheme.accentFormat());
        out.append(styled(literal(" "), ChatFormatting.RESET));
        out.append(translatable(translationKey));
        return out;
    }

    public static int textWidth(Font font, Component text) {
        return font == null || text == null ? 0 : font.width(text.getColoredString());
    }

    public static String substrByWidth(Font font, String text, int width) {
        if (font == null || text == null || width <= 0) return "";
        return font.substrByWidth(text, width);
    }

    public static Component keyDisplayName(InputConstants.Key key) {
        if (key == null) return empty();
        String name = key.getName();
        if (name == null) return empty();
        return I18n.exists(name) ? translatable(name) : literal(name.replace("key.keyboard.", "").toUpperCase());
    }

    // ------------------------------------------------------------------
    // Client / entity / world helpers
    // ------------------------------------------------------------------

    public static Screen getScreen(Minecraft minecraft) {
        return minecraft == null ? null : minecraft.screen;
    }

    public static boolean isScreenOpen(Minecraft minecraft) {
        return minecraft != null && minecraft.screen != null;
    }

    public static void open(Minecraft minecraft, Screen screen) {
        if (minecraft != null) {
            minecraft.setScreen(screen);
        }
    }

    public static void openHudEditor(Minecraft minecraft, Screen parent) {
        open(minecraft, new HudEditScreen(parent));
    }

    public static Screen optionsScreen(Minecraft minecraft, Screen parent) {
        return new OptionsScreen(parent, minecraft.options);
    }

    public static Screen menuTarget(Minecraft minecraft, Screen host, String which) {
        if ("selectWorld".equals(which)) return new SelectWorldScreen(host);
        if ("joinMultiplayer".equals(which)) return new JoinMultiplayerScreen(host);
        if ("accessibility".equals(which)) return new AccessibilityOptionsScreen(host, minecraft.options);
        return null;
    }

    public static void sendChat(Minecraft minecraft, String message) {
        if (minecraft != null && minecraft.player != null && message != null) {
            minecraft.player.chat(message);
        }
    }

    public static int fps() {
        return MinecraftAccessor.espectral$getFps();
    }

    public static int fps(Minecraft minecraft) {
        return MinecraftAccessor.espectral$getFps();
    }

    public static boolean isOnGround(Entity entity) {
        return entity != null && entity.onGround;
    }

    public static String dimensionId(Level level) {
        if (level == null || level.dimension == null || level.dimension.getType() == null) return null;
        ResourceLocation name = DimensionType.getName(level.dimension.getType());
        return name != null ? name.toString() : null;
    }

    public static String singleplayerWorldName(Minecraft minecraft) {
        if (minecraft == null || minecraft.getSingleplayerServer() == null) return null;
        return minecraft.getSingleplayerServer().getLevelName();
    }

    public static String languageCode() {
        return languageCode(Minecraft.getInstance());
    }

    public static String languageCode(Minecraft minecraft) {
        if (minecraft == null || minecraft.getLanguageManager() == null
                || minecraft.getLanguageManager().getSelected() == null) {
            return "en_us";
        }
        String code = minecraft.getLanguageManager().getSelected().getCode();
        return code == null ? "en_us" : code;
    }

    public static void openUri(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Util.getPlatform().openUri(new URI(url));
        } catch (Exception e) {
            LogManager.getLogger("espectral-menu").warn("Could not open URI {}", url, e);
        }
    }

    public static void openPath(Path path) {
        if (path == null) return;
        try {
            Util.getPlatform().openFile(path.toFile());
        } catch (Throwable t) {
            try {
                if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(path.toFile());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // Audio streaming helper (1.15.2 returns ChannelHandle directly)
    // ------------------------------------------------------------------

    public static void createStreamingHandle(ChannelAccess access, Consumer<ChannelAccess.ChannelHandle> onCreated) {
        if (access == null || onCreated == null) return;
        ChannelAccess.ChannelHandle handle = access.createHandle(Library.Pool.STREAMING);
        if (handle != null) {
            onCreated.accept(handle);
        }
    }

    // ------------------------------------------------------------------
    // Widgets (1.15.2 uses String labels)
    // ------------------------------------------------------------------

    public static Button button(int x, int y, int w, int h, Component label, Button.OnPress onPress) {
        return new Button(x, y, w, h, label == null ? "" : label.getColoredString(), onPress);
    }

    public static void setButtonLabel(Button button, Component label) {
        if (button != null) {
            button.setMessage(label == null ? "" : label.getColoredString());
        }
    }

    public static EditBox editBox(Font font, int x, int y, int w, int h, Component label) {
        return new EditBox(font, x, y, w, h, label == null ? "" : label.getString());
    }

    public static AbstractSliderButton slider(int x, int y, int w, int h, double initial,
            final DoubleFunction<Component> labelFn, final DoubleConsumer applyFn) {
        return new AbstractSliderButton(x, y, w, h, initial) {
            { updateMessage(); }
            @Override
            protected void updateMessage() {
                Component c = labelFn.apply(this.value);
                setMessage(c == null ? "" : c.getColoredString());
            }
            @Override
            protected void applyValue() {
                applyFn.accept(this.value);
            }
        };
    }

    public static int widgetHeight(AbstractWidget widget) {
        return widget == null ? 0 : ((WidgetAccess) widget).espectral$height();
    }

    public static String widgetLabel(AbstractWidget widget) {
        if (widget == null || widget.getMessage() == null) return "";
        return widget.getMessage();
    }

    // ------------------------------------------------------------------
    // ServerData helpers (1.15.2 uses String status/version/motd)
    // ------------------------------------------------------------------

    public static int serverStatusWidth(Font font, ServerData data) {
        return font == null || data == null || data.status == null ? 0 : font.width(data.status);
    }

    public static int serverVersionWidth(Font font, ServerData data) {
        return font == null || data == null || data.version == null ? 0 : font.width(data.version);
    }

    public static void resetServerPing(ServerData data) {
        if (data != null) {
            data.pinged = false;
            data.ping = -2L;
        }
    }

    public static void setServerMotd(ServerData data, Component motd) {
        if (data != null) {
            data.motd = motd == null ? "" : motd.getColoredString();
        }
    }

    // ------------------------------------------------------------------
    // 2D UI Drawing (RenderSystem matrix stack on 1.15.2)
    // ------------------------------------------------------------------

    public static void uiNextLayer(Object gfx) {
    }

    public static void uiPush(Object gfx, float dx, float dy) {
        RenderSystem.pushMatrix();
        RenderSystem.translatef(dx, dy, 0.0F);
    }

    public static void uiRotate(Object gfx, float radians) {
        RenderSystem.rotatef((float) Math.toDegrees(radians), 0.0F, 0.0F, 1.0F);
    }

    public static void uiPop(Object gfx) {
        RenderSystem.popMatrix();
    }

    public static void uiFill(Object gfx, int x0, int y0, int x1, int y1, int argb) {
        if (((argb >>> 24) & 0xFF) == 0) return;
        GuiComponent.fill(x0, y0, x1, y1, argb);
    }

    public static void uiOutline(Object gfx, int x, int y, int w, int h, int argb) {
        uiFill(gfx, x, y, x + w, y + 1, argb);
        uiFill(gfx, x, y + h - 1, x + w, y + h, argb);
        uiFill(gfx, x, y, x + 1, y + h, argb);
        uiFill(gfx, x + w - 1, y, x + w, y + h, argb);
    }

    /** Rounded translucent fallback for the Liquid Glass theme on 1.15.2. */
    public static void uiLiquidGlass(Object gfx, int x, int y, int w, int h,
            int radiusPx, int tintArgb, float blur, float refract, float dispersion, int rimArgb) {
        if (w <= 0 || h <= 0) return;
        int fill = (tintArgb >>> 24) < 0x80 ? ((tintArgb & 0x00FFFFFF) | 0x9E000000) : tintArgb;
        int rim = (rimArgb >>> 24) != 0 ? rimArgb : 0x70FFFFFF;
        if (radiusPx >= 3 && w >= 8 && h >= 8) {
            uiFill(gfx, x + 2, y, x + w - 2, y + 1, fill);
            uiFill(gfx, x + 1, y + 1, x + w - 1, y + 2, fill);
            uiFill(gfx, x, y + 2, x + w, y + h - 2, fill);
            uiFill(gfx, x + 1, y + h - 2, x + w - 1, y + h - 1, fill);
            uiFill(gfx, x + 2, y + h - 1, x + w - 2, y + h, fill);
            uiFill(gfx, x + 2, y, x + w - 2, y + 1, rim);
            uiFill(gfx, x + 2, y + h - 1, x + w - 2, y + h, (rim & 0x00FFFFFF) | 0x44000000);
        } else {
            uiFill(gfx, x, y, x + w, y + h, fill);
            uiOutline(gfx, x, y, w, h, rim);
        }
    }

    public static void uiFillGradient(Object gfx, int x0, int y0, int x1, int y1, int topArgb, int bottomArgb) {
        float ta = ((topArgb >>> 24) & 0xFF) / 255.0F;
        float tr = ((topArgb >>> 16) & 0xFF) / 255.0F;
        float tg = ((topArgb >>> 8) & 0xFF) / 255.0F;
        float tb = (topArgb & 0xFF) / 255.0F;
        float ba = ((bottomArgb >>> 24) & 0xFF) / 255.0F;
        float br = ((bottomArgb >>> 16) & 0xFF) / 255.0F;
        float bg = ((bottomArgb >>> 8) & 0xFF) / 255.0F;
        float bb = (bottomArgb & 0xFF) / 255.0F;

        RenderSystem.disableTexture();
        RenderSystem.enableBlend();
        RenderSystem.disableAlphaTest();
        RenderSystem.defaultBlendFunc();
        RenderSystem.shadeModel(GL11.GL_SMOOTH);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.getBuilder();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_COLOR);
        buf.vertex(x1, y0, 0.0D).color(tr, tg, tb, ta).endVertex();
        buf.vertex(x0, y0, 0.0D).color(tr, tg, tb, ta).endVertex();
        buf.vertex(x0, y1, 0.0D).color(br, bg, bb, ba).endVertex();
        buf.vertex(x1, y1, 0.0D).color(br, bg, bb, ba).endVertex();
        tess.end();

        RenderSystem.shadeModel(GL11.GL_FLAT);
        RenderSystem.disableBlend();
        RenderSystem.enableAlphaTest();
        RenderSystem.enableTexture();
    }

    public static void uiSprite(Object gfx, ResourceLocation spriteId, int x, int y, int w, int h, int argb) {
        if (spriteId == null || w <= 0 || h <= 0) return;
        ResourceLocation tex = id(spriteId.getNamespace(), "textures/gui/sprites/" + spriteId.getPath() + ".png");
        uiBlitUvColor(tex, x, y, w, h, 0.0F, 0.0F, 1.0F, 1.0F, argb);
    }

    public static void uiBlitUv(Object gfx, ResourceLocation texture, int x, int y, int w, int h,
            float u0, float v0, float u1, float v1) {
        uiBlitUvColor(texture, x, y, w, h, u0, v0, u1, v1, 0xFFFFFFFF);
    }

    private static void uiBlitUvColor(ResourceLocation texture, int x, int y, int w, int h,
            float u0, float v0, float u1, float v1, int argb) {
        if (texture == null || w <= 0 || h <= 0) return;
        float a = ((argb >>> 24) & 0xFF) / 255.0F;
        if (a <= 0.003F) return;
        float r = ((argb >>> 16) & 0xFF) / 255.0F;
        float g = ((argb >>> 8) & 0xFF) / 255.0F;
        float b = (argb & 0xFF) / 255.0F;

        Minecraft.getInstance().getTextureManager().bind(texture);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.getBuilder();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_COLOR_TEX);
        buf.vertex(x, y + h, 0.0D).color(r, g, b, a).uv(u0, v1).endVertex();
        buf.vertex(x + w, y + h, 0.0D).color(r, g, b, a).uv(u1, v1).endVertex();
        buf.vertex(x + w, y, 0.0D).color(r, g, b, a).uv(u1, v0).endVertex();
        buf.vertex(x, y, 0.0D).color(r, g, b, a).uv(u0, v0).endVertex();
        tess.end();
        RenderSystem.disableBlend();
    }

    public static void uiText(Object gfx, Font font, Component text, int x, int y, int argb, boolean shadow) {
        if (font == null || text == null || ((argb >>> 24) & 0xFF) < 4) return;
        String s = text.getColoredString();
        if (shadow) font.drawShadow(s, x, y, argb);
        else font.draw(s, x, y, argb);
    }

    public static void uiTextCentered(Object gfx, Font font, Component text, int cx, int y, int argb, boolean shadow) {
        if (font == null || text == null) return;
        String s = text.getColoredString();
        int x = cx - font.width(s) / 2;
        if (shadow) font.drawShadow(s, x, y, argb);
        else font.draw(s, x, y, argb);
    }

    public static void uiTextGradient(Object gfx, Font font, Component text, int x, int y,
            int leftArgb, int rightArgb, boolean shadow) {
        if (font == null || text == null) return;
        String s = text.getString();
        int n = s.length();
        int cx = x;
        for (int i = 0; i < n; i++) {
            float t = n <= 1 ? 0.0F : i / (float) (n - 1);
            int color = SuiteTheme.lerpArgb(leftArgb, rightArgb, t);
            String ch = String.valueOf(s.charAt(i));
            if (shadow) font.drawShadow(ch, cx, y, color);
            else font.draw(ch, cx, y, color);
            cx += font.width(ch);
        }
    }

    public static void uiTextCenteredGradient(Object gfx, Font font, Component text, int cx, int y,
            int leftArgb, int rightArgb, boolean shadow) {
        if (font == null || text == null) return;
        uiTextGradient(gfx, font, text, cx - font.width(text.getString()) / 2, y, leftArgb, rightArgb, shadow);
    }

    public static void uiTextScaledGradient(Object gfx, Font font, String text, int x, int y, float scale,
            int leftArgb, int rightArgb, int shadowArgb) {
        if (font == null || text == null || text.isEmpty()) return;
        RenderSystem.pushMatrix();
        RenderSystem.translatef(x, y, 0.0F);
        RenderSystem.scalef(scale, scale, 1.0F);
        int n = text.length();
        int cx = 0;
        for (int i = 0; i < n; i++) {
            float t = n <= 1 ? 0.0F : i / (float) (n - 1);
            int color = SuiteTheme.lerpArgb(leftArgb, rightArgb, t);
            String ch = String.valueOf(text.charAt(i));
            if (((shadowArgb >>> 24) & 0xFF) >= 4) {
                font.draw(ch, cx + 1, 1, shadowArgb);
            }
            font.draw(ch, cx, 0, color);
            cx += font.width(ch);
        }
        RenderSystem.popMatrix();
    }

    public static void uiTooltip(Object gfx, Font font, Component text, int mouseX, int mouseY) {
        if (font == null || text == null) return;
        String raw = text.getString();
        if (raw.isEmpty()) return;
        String[] lines = raw.split("\n");
        int maxW = 0;
        for (String line : lines) {
            int w = font.width(line);
            if (w > maxW) maxW = w;
        }
        int boxW = maxW + 8;
        int boxH = lines.length * 10 + 6;
        Minecraft mc = Minecraft.getInstance();
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        int x = mouseX + 10;
        int y = mouseY - 10;
        if (x + boxW > sw - 4) x = Math.max(4, mouseX - boxW - 6);
        if (y + boxH > sh - 4) y = Math.max(4, sh - boxH - 4);
        if (y < 4) y = 4;

        RenderSystem.pushMatrix();
        RenderSystem.translatef(0.0F, 0.0F, 300.0F);
        uiFill(gfx, x, y, x + boxW, y + boxH, 0xF0100C14);
        uiOutline(gfx, x, y, boxW, boxH, SuiteTheme.panelEdge());
        for (int i = 0; i < lines.length; i++) {
            font.drawShadow(lines[i], x + 4, y + 4 + i * 10, i == 0 ? 0xFFFFFFFF : 0xFFA0A4AC);
        }
        RenderSystem.popMatrix();
    }

    public static void uiScissor(Object gfx, int x0, int y0, int x1, int y1) {
        Window win = Minecraft.getInstance().getWindow();
        double scale = win.getGuiScale();
        int sx = (int) Math.floor(x0 * scale);
        int sy = (int) Math.floor((win.getGuiScaledHeight() - y1) * scale);
        int sw = Math.max(0, (int) Math.ceil((x1 - x0) * scale));
        int sh = Math.max(0, (int) Math.ceil((y1 - y0) * scale));
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(sx, sy, sw, sh);
    }

    public static void uiScissorEnd(Object gfx) {
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
    }

    // ------------------------------------------------------------------
    // HUD overlay rendering & icons & chat heads
    // ------------------------------------------------------------------

    public static void drawHudOverlays(Minecraft minecraft) {
        if (minecraft == null || minecraft.options.hideGui) return;
        int sw = minecraft.getWindow().getGuiScaledWidth();
        int sh = minecraft.getWindow().getGuiScaledHeight();
        Font font = minecraft.font;

        List<HudEngine.Block> blocks = HudEngine.getInstance().blocks(minecraft);
        HudTheme theme = HudTheme.current();
        for (HudEngine.Block block : blocks) {
            int maxW = 0;
            int totalH = 0;
            for (HudEngine.Row row : block.rows) {
                int iconW = row.icon != null ? row.icon.size() + 3 : 0;
                int w = iconW + font.width(row.text);
                if (w > maxW) maxW = w;
                totalH += HudEditLogic.rowHeight(row);
            }
            int boxW = maxW + HudLayout.PAD * 2;
            int boxH = totalH + HudLayout.PAD * 2;
            int[] pos = HudLayout.pos(block.id, sw, sh, boxW, boxH);
            if (theme.isLiquidGlass()) {
                int radius = Math.min(8, Math.max(5, boxH / 3));
                uiLiquidGlass(GFX, pos[0], pos[1], boxW, boxH, radius, theme.fill, 0.36f, 13.5f, 3.2f, theme.frame);
            } else {
                if (theme.hasFill()) {
                    uiFill(GFX, pos[0], pos[1], pos[0] + boxW, pos[1] + boxH, theme.fill);
                }
                if (theme.hasFrame()) {
                    uiOutline(GFX, pos[0], pos[1], boxW, boxH, theme.frame);
                }
            }
            int rowTop = pos[1] + HudLayout.PAD;
            for (HudEngine.Row row : block.rows) {
                int rowH = HudEditLogic.rowHeight(row);
                int iconW = 0;
                if (row.icon != null) {
                    int sz = row.icon.size();
                    drawIcon(GFX, minecraft, row.icon, pos[0] + HudLayout.PAD, rowTop + (rowH - sz) / 2);
                    iconW = sz + 3;
                }
                int textY = rowTop + (rowH - 9) / 2;
                if (theme.shadow) {
                    font.drawShadow(row.text, pos[0] + HudLayout.PAD + iconW, textY, theme.text);
                } else {
                    font.draw(row.text, pos[0] + HudLayout.PAD + iconW, textY, theme.text);
                }
                rowTop += rowH;
            }
        }

        MediaHudCard.draw(GFX, minecraft, sw, sh);
        MediaToast.render(GFX, minecraft);
        AgentHud.render(GFX, font);
    }

    public static void drawIcon(Object gfx, Minecraft minecraft, HudIcon icon, int x, int y) {
        if (icon == null || minecraft == null) return;
        if (icon.kind == HudIcon.Kind.ITEM && icon.item != null) {
            minecraft.getItemRenderer().renderAndDecorateItem(icon.item, x, y);
        } else if (icon.kind == HudIcon.Kind.EFFECT && icon.effect != null) {
            TextureAtlasSprite sprite = minecraft.getMobEffectTextures().get(icon.effect);
            if (sprite != null) {
                minecraft.getTextureManager().bind(sprite.atlas().location());
                RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
                GuiComponent.blit(x, y, 0, icon.size(), icon.size(), sprite);
            }
        } else if (icon.kind == HudIcon.Kind.HEART) {
            minecraft.getTextureManager().bind(GuiComponent.GUI_ICONS_LOCATION);
            RenderSystem.enableBlend();
            RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            GuiComponent.blit(x, y, 16.0F, 0.0F, 9, 9, 256, 256);
            GuiComponent.blit(x, y, 52.0F, 0.0F, 9, 9, 256, 256);
            RenderSystem.disableBlend();
        }
    }

    public static void drawChatHead(ResourceLocation skin, int x, int y, float alpha) {
        if (skin == null || alpha <= 0.02F) return;
        int argb = (Math.round(Math.min(1.0F, Math.max(0.0F, alpha)) * 255.0F) << 24) | 0xFFFFFF;
        uiBlitUvColor(skin, x, y, ChatHeads.HEAD_SIZE, ChatHeads.HEAD_SIZE,
                8.0F / 64.0F, 8.0F / 64.0F, 16.0F / 64.0F, 16.0F / 64.0F, argb);
        uiBlitUvColor(skin, x, y, ChatHeads.HEAD_SIZE, ChatHeads.HEAD_SIZE,
                40.0F / 64.0F, 8.0F / 64.0F, 48.0F / 64.0F, 16.0F / 64.0F, argb);
    }
}
