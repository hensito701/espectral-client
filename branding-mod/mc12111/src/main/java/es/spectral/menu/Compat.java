package es.spectral.menu;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;

/** Screen-opening compatibility for 1.21.11. */
public final class Compat {

    /** Loader token for the minecraft:brand handshake ({@code espectral:<loader>[:<version>]}). */
    public static String brandLoader() {
        return "fabric";
    }

    public static void open(Minecraft minecraft, Screen screen) {
        minecraft.setScreen(screen);
    }

    public static Screen optionsScreen(Minecraft minecraft, Screen back) {
        return new OptionsScreen(back, minecraft.options);
    }

    public static boolean isScreenOpen(Minecraft minecraft) {
        return minecraft.screen != null;
    }

    public static Screen getScreen(Minecraft minecraft) {
        return minecraft.screen;
    }

    public static boolean isOverlayActive(Minecraft minecraft) {
        return minecraft.getOverlay() != null;
    }

    public static void sendChat(Minecraft minecraft, String text) {
        if (minecraft.player != null && minecraft.player.connection != null) {
            if (text.startsWith("/")) {
                minecraft.player.connection.sendCommand(text.substring(1));
            } else {
                minecraft.player.connection.sendChat(text);
            }
        }
    }

    /**
     * Draws the Espectral text HUD overlays: {@link HudEngine} left stack
     * top-left, potion column top-right. White text with shadow. Skips when
     * there is no player/world or the vanilla HUD is hidden (F1).
     */
    /** Now-playing toast for the Media Player (drawn over the HUD, top-left). */
    public static void drawMediaToast(Minecraft minecraft, net.minecraft.client.gui.GuiGraphics graphics) {
        if (minecraft == null || graphics == null) return;
        if (minecraft.player == null || minecraft.level == null) return;
        es.spectral.menu.media.MediaToast.render(graphics, minecraft);
    }

    /**
     * Now-playing card: the Media Player's track as a movable HUD block, placed by
     * {@link es.spectral.menu.HudLayout} like the text blocks. Hidden with the
     * vanilla HUD (F1), mirroring {@link #drawHudOverlays}.
     */
    public static void drawMediaHud(Minecraft minecraft, net.minecraft.client.gui.GuiGraphics graphics) {
        if (minecraft == null || graphics == null) return;
        if (minecraft.player == null || minecraft.level == null) return;
        if (minecraft.options.hideGui) return;
        es.spectral.menu.media.MediaHudCard.draw(graphics, minecraft, graphics.guiWidth(), graphics.guiHeight());
    }

    public static void drawHudOverlays(Minecraft minecraft,
            net.minecraft.client.gui.GuiGraphics graphics) {
        if (minecraft == null || graphics == null) return;
        if (minecraft.player == null || minecraft.level == null) return;
        if (minecraft.options.hideGui) return;
        net.minecraft.client.gui.Font font = minecraft.font;
        if (font == null) return;
        int guiW = graphics.guiWidth();
        int guiH = graphics.guiHeight();
        java.util.List<HudEngine.Block> blocks = HudEngine.getInstance().blocks(minecraft);
        if (blocks.isEmpty()) return; // the default: every overlay off, no theme lookup per frame
        es.spectral.menu.HudTheme hudTheme = es.spectral.menu.HudTheme.current();
        for (HudEngine.Block block : blocks) {
            int w = blockWidth(font, block);
            int h = blockHeight(block);
            int[] pos = HudLayout.pos(block.id, guiW, guiH, w, h);
            int x = pos[0], y = pos[1];
            // Backing box + optional 1-px frame (theme; alpha-0 disables each).
            if (hudTheme.isLiquidGlass()) {
                int radius = Math.min(8, Math.max(5, h / 3));
                uiLiquidGlass(graphics, x, y, w, h, radius, hudTheme.fill, 0.36f, 13.5f, 3.2f, hudTheme.frame);
            } else {
                if (hudTheme.hasFill()) {
                    graphics.fill(x, y, x + w, y + h, hudTheme.fill);
                }
                if (hudTheme.hasFrame()) {
                    graphics.fill(x, y, x + w, y + 1, hudTheme.frame);
                    graphics.fill(x, y + h - 1, x + w, y + h, hudTheme.frame);
                    graphics.fill(x, y, x + 1, y + h, hudTheme.frame);
                    graphics.fill(x + w - 1, y, x + w, y + h, hudTheme.frame);
                }
            }
            int rowTop = y + HudLayout.PAD;
            for (HudEngine.Row row : block.rows) {
                int rowH = HudEditLogic.rowHeight(row);
                int iconW = 0;
                if (row.icon != null) {
                    int iconSize = row.icon.size();
                    drawIcon(graphics, minecraft, row.icon,
                            x + HudLayout.PAD, rowTop + (rowH - iconSize) / 2);
                    iconW = iconSize + 3;
                }
                int textY = rowTop + (rowH - 9) / 2;
                graphics.drawString(font, row.text, x + HudLayout.PAD + iconW, textY, hudTheme.text, hudTheme.shadow);
                rowTop += rowH;
            }
        }
    }

    /**
     * Draws one overlay row icon at its native size (hearts 9px, items
     * 16px, effect sprites 18px).
     */
    public static void drawIcon(net.minecraft.client.gui.GuiGraphics gfx,
            Minecraft minecraft, HudIcon icon, int x, int y) {
        if (gfx == null || icon == null) return;
        switch (icon.kind) {
            case HEART: {
                if (icon.heart == null) break;
                boolean hardcore = minecraft != null && minecraft.level != null
                        && minecraft.level.getLevelData().isHardcore();
                // Gui.HeartType is package-private in 1.21.11, so build the
                // same full-heart sprite id getSprite(hardcore,false,false)
                // would return (hud/heart/<variant>[_hardcore]_full).
                String variant;
                switch (icon.heart) {
                    case POISIONED: variant = "poisoned_"; break;
                    case WITHERED: variant = "withered_"; break;
                    case ABSORBING: variant = "absorbing_"; break;
                    case FROZEN: variant = "frozen_"; break;
                    case NORMAL:
                    default: variant = ""; break;
                }
                Identifier s = Identifier.withDefaultNamespace(
                        "hud/heart/" + variant + (hardcore ? "hardcore_" : "") + "full");
                gfx.blitSprite(RenderPipelines.GUI_TEXTURED, s, x, y, 9, 9);
                break;
            }
            case ITEM:
                if (icon.item != null) gfx.renderItem(icon.item, x, y);
                break;
            case EFFECT: {
                Identifier s = net.minecraft.client.gui.Gui.getMobEffectSprite(icon.effect);
                gfx.blitSprite(RenderPipelines.GUI_TEXTURED, s, x, y, 18, 18);
                break;
            }
        }
    }

    /** Widest row width + padding — the overlay box width. */
    private static int blockWidth(net.minecraft.client.gui.Font font, HudEngine.Block block) {
        int w = 0;
        for (HudEngine.Row row : block.rows) {
            w = Math.max(w, HudEditLogic.rowWidth(font, row));
        }
        return w + HudLayout.PAD * 2;
    }

    /** Padding + summed row heights — the overlay box height. */
    private static int blockHeight(HudEngine.Block block) {
        int h = HudLayout.PAD * 2;
        for (HudEngine.Row row : block.rows) {
            h += HudEditLogic.rowHeight(row);
        }
        return h;
    }

    /** Opens the drag-to-move HUD overlay editor. */
    public static void openHudEditor(Minecraft minecraft, Screen parent) {
        open(minecraft, new es.spectral.menu.ui.HudEditScreen(parent));
    }

    /**
     * Draws a ChatHeads player head at chat-local (x, y). No-op on null
     * input; callers resolve the skin through {@link ChatHeads} (gated on
     * the {@code chatheads} feature flag), so a disabled feature never
     * reaches this call with a skin.
     */
    public static void drawChatHead(net.minecraft.client.gui.GuiGraphics graphics,
            net.minecraft.world.entity.player.PlayerSkin skin, int x, int y, int size) {
        if (graphics == null || skin == null) return;
        net.minecraft.client.gui.components.PlayerFaceRenderer.draw(graphics, skin, x, y, size);
    }

    /**
     * Resolves the voxelized player model for a third-person render state.
     * Returns {@code null} (caller keeps the vanilla model) when the
     * {@code skin3d} feature is off, the state carries no usable skin, or the
     * skin texture has not downloaded yet. Slim comes from the skin; the
     * renderer variant is only a fallback for unknown model types.
     */
    public static PlayerModel voxelForState(AvatarRenderState state, boolean rendererSlim) {
        if (!ClientConfig.getInstance().isFeatureEnabled("skin3d")) return null;
        if (state == null || state.skin == null || state.skin.body() == null) return null;
        boolean slim = state.skin.model() == PlayerModelType.SLIM
                || (state.skin.model() != PlayerModelType.WIDE && rendererSlim);
        return SkinModelCache.getOrBuild(Minecraft.getInstance(), state.skin.body().texturePath(), slim);
    }

    /**
     * Resolves the voxelized player model for the first-person hand path,
     * which only carries the skin id (slim comes from the renderer variant).
     * Returns {@code null} when the feature is off or the texture is missing.
     */
    public static PlayerModel voxelForHand(Identifier skinId, boolean slim) {
        if (!ClientConfig.getInstance().isFeatureEnabled("skin3d")) return null;
        if (skinId == null) return null;
        return SkinModelCache.getOrBuild(Minecraft.getInstance(), skinId, slim);
    }
    /**
     * Suite painter primitive: filled rectangle in the lane's own
     * {@code GuiGraphics} idiom. Anything else is ignored.
     */
    public static void uiFill(Object gfx, int x1, int y1, int x2, int y2, int argb) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.fill(x1, y1, x2, y2, argb);
        }
    }

    /**
     * Suite painter primitive: clips everything drawn before the matching
     * {@link #uiScissorEnd} to a rectangle. The server-list button column uses it
     * so buttons scrolled past the list edge do not paint over the header or
     * footer. Scissors nest, so every call needs exactly one end call.
     */
    public static void uiScissor(Object gfx, int x1, int y1, int x2, int y2) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.enableScissor(x1, y1, x2, y2);
        }
    }

    /** Suite painter primitive: ends the scissor opened by {@link #uiScissor}. */
    public static void uiScissorEnd(Object gfx) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.disableScissor();
        }
    }

    /** Suite painter primitive: vertical gradient rectangle. */
    public static void uiFillGradient(Object gfx, int x1, int y1, int x2, int y2,
            int argbTop, int argbBottom) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.fillGradient(x1, y1, x2, y2, argbTop, argbBottom);
        }
    }

    /** Suite painter primitive: 1 px rectangle outline, drawn as four fills. */
    public static void uiOutline(Object gfx, int x, int y, int w, int h, int argb) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphics graphics)) {
            return;
        }
        graphics.fill(x, y, x + w, y + 1, argb);
        graphics.fill(x, y + h - 1, x + w, y + h, argb);
        graphics.fill(x, y, x + 1, y + h, argb);
        graphics.fill(x + w - 1, y, x + w, y + h, argb);
    }

    /** Rounded translucent fallback for the Liquid Glass theme on 1.21.x lanes. */
    public static void uiLiquidGlass(Object gfx, int x, int y, int w, int h,
            int radiusPx, int tintArgb, float blur, float refract, float dispersion, int rimArgb) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) || w <= 0 || h <= 0) {
            return;
        }
        int tintAlpha = tintArgb >>> 24;
        int rimAlpha = rimArgb >>> 24;
        if (tintAlpha == 0 && rimAlpha == 0) {
            return;
        }
        int rim = rimAlpha != 0 ? rimArgb : 0x70FFFFFF;
        int sideRim = (rim & 0x00FFFFFF) | (Math.max(1, ((rim >>> 24) * 2) / 3) << 24);
        int bottomRim = (rim & 0x00FFFFFF) | (Math.max(1, (rim >>> 24) / 2) << 24);
        if (radiusPx >= 3 && w >= 8 && h >= 8) {
            graphics.fill(x + 2, y, x + w - 2, y + 1, tintArgb);
            graphics.fill(x + 1, y + 1, x + w - 1, y + 2, tintArgb);
            graphics.fill(x, y + 2, x + w, y + h - 2, tintArgb);
            graphics.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, tintArgb);
            graphics.fill(x + 2, y + h - 1, x + w - 2, y + h, tintArgb);
            graphics.fill(x + 2, y, x + w - 2, y + 1, rim);
            graphics.fill(x, y + 2, x + 1, y + h - 2, sideRim);
            graphics.fill(x + w - 1, y + 2, x + w, y + h - 2, sideRim);
            graphics.fill(x + 2, y + h - 1, x + w - 2, y + h, bottomRim);
        } else {
            graphics.fill(x, y, x + w, y + h, tintArgb);
            uiOutline(graphics, x, y, w, h, rim);
        }
    }

    /** Suite painter primitive: left-aligned text. */
    public static void uiText(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int x, int y, int argb, boolean shadow) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics && font != null
                && text != null) {
            graphics.drawString(font, text, x, y, argb, shadow);
        }
    }

    /**
     * Suite painter primitive: text centred on {@code cx}. The shadow is an
     * offset darkened copy, matching the vanilla shadow tone.
     */
    public static void uiTextCentered(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int cx, int y, int argb, boolean shadow) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphics graphics)
                || font == null || text == null) {
            return;
        }
        int left = cx - font.width(text) / 2;
        if (shadow) {
            int shadowArgb = (argb & 0xFCFCFC) >> 2 | 0xFF000000;
            graphics.drawString(font, text, left + 1, y + 1, shadowArgb, false);
        }
        graphics.drawString(font, text, left, y, argb, false);
    }
    /**
     * Suite painter primitive: left-aligned text with a horizontal
     * per-character gradient (light left, deep right). Drawn one code point
     * at a time in the lane's own {@code GuiGraphics} idiom; anything else
     * is ignored. Plain {@code Component.getString()} text: gold labels carry
     * no inline formatting, so no style runs are lost.
     */
    public static void uiTextGradient(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int x, int y,
            int argbLeft, int argbRight, boolean shadow) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphics graphics)
                || font == null || text == null) {
            return;
        }
        String s = text.getString();
        int total = font.width(s);
        if (total <= 0) {
            return;
        }
        int cx = x;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int w = font.width(ch);
            float t = (float) (cx - x + w / 2) / (float) total;
            int color = es.spectral.menu.ui.SuiteTheme.lerpArgb(argbLeft, argbRight, t);
            graphics.drawString(font, net.minecraft.network.chat.Component.literal(ch),
                    cx, y, color, shadow);
            cx += w;
            i += Character.charCount(cp);
        }
    }

    /**
     * Suite painter primitive: gradient text centred on {@code cx}. Same
     * per-character interpolation as {@link #uiTextGradient}; the shadow, if
     * any, is drawn per character by the graphics object.
     */
    public static void uiTextCenteredGradient(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int cx, int y,
            int argbLeft, int argbRight, boolean shadow) {
        if (gfx == null || font == null || text == null) {
            return;
        }
        int total = font.width(text.getString());
        if (total <= 0) {
            return;
        }
        uiTextGradient(gfx, font, text, cx - total / 2, y, argbLeft, argbRight, shadow);
    }

    /**
     * Title-menu primitive: blits the UV window ({@code u0},{@code v0})–
     * ({@code u1},{@code v1}) of a standalone texture onto the rectangle at
     * ({@code x},{@code y}) sized {@code w}×{@code h}.
     *
     * <p>Vanilla's {@code blit(Identifier, x0, y0, x1, y1, …)} takes its four
     * floats as <b>u0, u1, v0, v1</b> (verified in the 1.21.11 bytecode: they
     * go straight into {@code BlitRenderState(u0, u1, v0, v1)}), not as two
     * corners; passing {@code 0,0,1,1} collapses the quad onto one texel.
     */
    public static void uiBlitUv(Object gfx, Identifier id, int x, int y, int w, int h,
            float u0, float v0, float u1, float v1) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics && id != null) {
            graphics.blit(id, x, y, x + w, y + h, u0, u1, v0, v1);
        }
    }

    /**
     * Draws a GUI-atlas sprite (assets/<ns>/textures/gui/sprites/<path>.png)
     * scaled to w×h, multiplied by {@code argb} (tint + opacity; use
     * {@code 0xFFFFFFFF} for the untouched sprite). Alpha-safe — use this for
     * the logo and decorative art.
     */
    public static void uiSprite(Object gfx, Identifier spriteId, int x, int y, int w, int h,
            int argb) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics && spriteId != null
                && (argb >>> 24) != 0) {
            graphics.blitSprite(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED,
                    spriteId, x, y, w, h, argb);
        }
    }

    /** Pushes a sub-pixel translation onto the pose stack; pair with {@link #uiPop}. */
    public static void uiPush(Object gfx, float dx, float dy) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.pose().pushMatrix();
            graphics.pose().translate(dx, dy);
        }
    }

    /** Rotates the current pose by {@code radians} (clockwise on screen); use inside {@link #uiPush}. */
    public static void uiRotate(Object gfx, float radians) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.pose().rotate(radians);
        }
    }

    /** Starts a new GUI stratum: everything drawn after it lands above what came before, text included. */
    public static void uiNextLayer(Object gfx) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.nextStratum();
        }
    }

    /** Pops the pose pushed by {@link #uiPush}. */
    public static void uiPop(Object gfx) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics) {
            graphics.pose().popMatrix();
        }
    }

    /**
     * Queues a vanilla tooltip for this frame at the mouse position. Split
     * through the font so {@code \n} starts a new line and long text wraps.
     */
    public static void uiTooltip(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int mouseX, int mouseY) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphics graphics && font != null
                && text != null) {
            graphics.setTooltipForNextFrame(font.split(text, 220), mouseX, mouseY);
        }
    }

    /**
     * Title-menu primitive: horizontal-gradient text drawn at a uniform scale.
     * Translates to ({@code x}, {@code y}), scales, draws at the origin through
     * {@link #uiTextGradient} (with a hard {@code shadowArgb} shadow one
     * game pixel down-right), then restores
     * the pose.
     */
    public static void uiTextScaledGradient(Object gfx, net.minecraft.client.gui.Font font,
            String text, int x, int y, float scale, int argbLeft, int argbRight, int shadowArgb) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphics graphics)
                || font == null || text == null) {
            return;
        }
        graphics.pose().pushMatrix();
        graphics.pose().translate(x, y);
        graphics.pose().scale(scale, scale);
        net.minecraft.network.chat.Component line = net.minecraft.network.chat.Component.literal(text);
        // Hard shadow one game pixel down-right in the given colour (the site's
        // purple title shadow), instead of vanilla's darkened-text shadow.
        uiTextGradient(graphics, font, line, 1, 1, shadowArgb, shadowArgb, false);
        uiTextGradient(graphics, font, line, 0, 0, argbLeft, argbRight, false);
        graphics.pose().popMatrix();
    }

    /** Title-menu navigation targets. Unknown keys yield null. */
    public static Screen menuTarget(Minecraft minecraft, Screen back, String which) {
        if (minecraft == null || which == null) {
            return null;
        }
        switch (which) {
            case "selectWorld":
                return new net.minecraft.client.gui.screens.worldselection.SelectWorldScreen(back);
            case "joinMultiplayer":
                return new net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen(back);
            case "accessibility":
                return new net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen(
                        back, minecraft.options);
            default:
                return null;
        }
    }


    /**
     * Opens the canonical support URL in the system browser. Called only
     * after the SuiteConfirmScreen confirmation, never with parameters.
     */
    public static void openUri(String uri) {
        if (uri == null || uri.isBlank()) return;
        try {
            net.minecraft.util.Util.getPlatform().openUri(uri);
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger("espectral-menu")
                    .warn("Could not open support URL", e);
        }
    }

    /** Opens a folder in the OS file browser. */
    public static void openPath(java.nio.file.Path path) {
        net.minecraft.util.Util.getPlatform().openPath(path);
    }

    /** Main render target (agent screenshot source). */
    public static com.mojang.blaze3d.pipeline.RenderTarget mainRenderTarget(Minecraft minecraft) {
        return minecraft != null ? minecraft.getMainRenderTarget() : null;
    }

    /**
     * False: 1.21.11 only resizes the main target on window events, so agent
     * custom-size captures are unsupported on this lane.
     */
    public static boolean supportsSizedCapture() {
        return false;
    }

    /** F1 state: true when the HUD is hidden. */
    public static boolean hudHidden(Minecraft minecraft) {
        return minecraft.options.hideGui;
    }

    public static void setHudHidden(Minecraft minecraft, boolean hidden) {
        minecraft.options.hideGui = hidden;
    }

    /** submitModel without a crumbling overlay (the overload set differs per version). */
    public static <S> void submitModel(net.minecraft.client.renderer.SubmitNodeCollector collector,
            net.minecraft.client.model.Model<? super S> model, S state, com.mojang.blaze3d.vertex.PoseStack pose,
            net.minecraft.client.renderer.rendertype.RenderType renderType, int light, int overlay, int outline) {
        collector.submitModel(model, state, pose, renderType, light, overlay, outline, null);
    }

    /** AbstractWidget visibility / hover helpers (26.4 made {@code visible} protected and removed {@code isHoveredOrFocused}). */
    public static boolean isVisible(net.minecraft.client.gui.components.AbstractWidget widget) {
        return widget.visible;
    }

    public static void setVisible(net.minecraft.client.gui.components.AbstractWidget widget, boolean visible) {
        widget.visible = visible;
    }

    public static boolean isHoveredOrFocused(net.minecraft.client.gui.components.AbstractWidget widget) {
        return widget.isHoveredOrFocused();
    }

    /** Releases GPU resources owned by this lane on client shutdown (no-op without shader pass). */
    public static void onClientClose() {}

    /** Schedules a safe render-thread reset after resource reload (no-op without shader pass). */
    public static void onResourceReload() {}

    /** Plays the standard UI button click sound (26.4 changed {@code SimpleSoundInstance.forUI} overloads). */
    public static void playUiClickSound(Minecraft minecraft) {
        if (minecraft != null) {
            minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                    net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }
}
