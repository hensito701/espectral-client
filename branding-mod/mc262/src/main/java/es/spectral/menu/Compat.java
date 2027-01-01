package es.spectral.menu;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;

/** Screen-opening compatibility for 26.2 (setScreen moved to Gui). */
public final class Compat {

    /** Loader token for the minecraft:brand handshake ({@code espectral:<loader>[:<version>]}). */
    public static String brandLoader() {
        return "fabric";
    }

    public static void open(Minecraft minecraft, Screen screen) {
        minecraft.setScreenAndShow(screen);
    }

    public static Screen optionsScreen(Minecraft minecraft, Screen back) {
        return new OptionsScreen(back, minecraft.options, false);
    }

    public static boolean isScreenOpen(Minecraft minecraft) {
        return minecraft.gui != null && minecraft.gui.screen() != null;
    }

    public static Screen getScreen(Minecraft minecraft) {
        return minecraft.gui != null ? minecraft.gui.screen() : null;
    }

    public static boolean isOverlayActive(Minecraft minecraft) {
        // 26.2 moved getOverlay() onto Gui#overlay(); 26.1 (which shares this
        // source set) still declares getOverlay() on Minecraft.
        try {
            if (minecraft.gui != null) {
                try {
                    return minecraft.gui.getClass().getMethod("overlay").invoke(minecraft.gui) != null;
                } catch (NoSuchMethodException ignored) {
                    // 26.1 path below
                }
            }
            return minecraft.getClass().getMethod("getOverlay").invoke(minecraft) != null;
        } catch (Throwable t) {
            return false;
        }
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
     * Submits the Espectral text HUD overlays into the 26.2 extraction
     * pipeline: {@link HudEngine} left stack top-left, potion column
     * top-right. White text with shadow. Skips when there is no player/world
     * or the vanilla HUD is hidden (F1).
     */
    /** Now-playing toast for the Media Player (drawn over the HUD, top-left). */
    public static void drawMediaToast(Minecraft minecraft, net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
        if (minecraft == null || extractor == null) return;
        if (minecraft.player == null || minecraft.level == null) return;
        es.spectral.menu.media.MediaToast.render(extractor, minecraft);
    }

    /**
     * Now-playing card: the Media Player's track as a movable HUD block, placed by
     * {@link es.spectral.menu.HudLayout} like the text blocks. Hidden with the
     * vanilla HUD (F1), mirroring {@link #drawHudOverlays}.
     */
    public static void drawMediaHud(Minecraft minecraft, net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
        if (minecraft == null || extractor == null) return;
        if (minecraft.player == null || minecraft.level == null) return;
        if (minecraft.gui != null && minecraft.gui.hud != null && minecraft.gui.hud.isHidden()) return;
        es.spectral.menu.media.MediaHudCard.draw(extractor, minecraft, extractor.guiWidth(), extractor.guiHeight());
    }

    public static void drawHudOverlays(Minecraft minecraft,
            net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
        if (minecraft == null || extractor == null) return;
        if (minecraft.player == null || minecraft.level == null) return;
        if (minecraft.gui != null && minecraft.gui.hud != null && minecraft.gui.hud.isHidden()) return;
        net.minecraft.client.gui.Font font = minecraft.font;
        if (font == null) return;
        int guiW = extractor.guiWidth();
        int guiH = extractor.guiHeight();
        java.util.List<HudEngine.Block> blocks = HudEngine.getInstance().blocks(minecraft);
        if (blocks.isEmpty()) return; // the default: every overlay off, no theme lookup per frame
        es.spectral.menu.HudTheme hudTheme = es.spectral.menu.HudTheme.current();
        for (HudEngine.Block block : blocks) {
            int w = blockWidth(font, block);
            int h = blockHeight(block);
            int[] pos = HudLayout.pos(block.id, guiW, guiH, w, h);
            int x = pos[0], y = pos[1];
            // Backing box + optional 1-px frame (theme; alpha-0 disables each
            // — the extractor drops alpha-0 fills anyway).
            if (hudTheme.isLiquidGlass()) {
                int radius = Math.min(8, Math.max(5, h / 3));
                uiLiquidGlass(extractor, x, y, w, h, radius, hudTheme.fill, 0.36f, 13.5f, 3.2f, hudTheme.frame);
            } else {
                extractor.fill(x, y, x + w, y + h, hudTheme.fill);
                if (hudTheme.hasFrame()) {
                    extractor.fill(x, y, x + w, y + 1, hudTheme.frame);
                    extractor.fill(x, y + h - 1, x + w, y + h, hudTheme.frame);
                    extractor.fill(x, y, x + 1, y + h, hudTheme.frame);
                    extractor.fill(x + w - 1, y, x + w, y + h, hudTheme.frame);
                }
            }
            int rowTop = y + HudLayout.PAD;
            for (HudEngine.Row row : block.rows) {
                int rowH = HudEditLogic.rowHeight(row);
                int iconW = 0;
                if (row.icon != null) {
                    int size = row.icon.size();
                    drawIcon(extractor, minecraft, row.icon,
                            x + HudLayout.PAD, rowTop + (rowH - size) / 2);
                    iconW = size + 3;
                }
                extractor.text(font, row.text,
                        x + HudLayout.PAD + iconW, rowTop + (rowH - 9) / 2,
                        hudTheme.text, hudTheme.shadow);
                rowTop += rowH;
            }
        }
    }

    /**
     * Draws one overlay row icon at its native size: hearts as the vanilla
     * {@code hud/heart} sprite for the row's variant (hardcore-aware),
     * armor pieces as the item icon, potion effects as the vanilla
     * mob-effect sprite.
     */
    public static void drawIcon(net.minecraft.client.gui.GuiGraphicsExtractor gfx,
            Minecraft minecraft, HudIcon icon, int x, int y) {
        if (gfx == null || icon == null) return;
        switch (icon.kind) {
            case HEART: {
                boolean hardcore = minecraft != null && minecraft.level != null
                        && minecraft.level.getLevelData().isHardcore();
                gfx.blitSprite(RenderPipelines.GUI_TEXTURED,
                        heartSprite(icon.heart, hardcore), x, y, 9, 9);
                break;
            }
            case ITEM:
                if (icon.item != null) {
                    gfx.item(icon.item, x, y);
                }
                break;
            case EFFECT:
                if (icon.effect != null) {
                    gfx.blitSprite(RenderPipelines.GUI_TEXTURED,
                            net.minecraft.client.gui.Hud.getMobEffectSprite(icon.effect),
                            x, y, 18, 18);
                }
                break;
        }
    }

    /**
     * Vanilla {@code hud/heart} full sprite for a heart variant. Paths mirror
     * the private {@code Hud.HeartType} table in 26.2 (which is not visible
     * outside {@code net.minecraft.client.gui}, so the sprite id is built
     * directly instead of going through {@code HeartType.valueOf}).
     */
    private static Identifier heartSprite(HudIcon.Heart heart, boolean hardcore) {
        String variant;
        if (heart == null) {
            variant = "";
        } else {
            switch (heart) {
                case POISIONED: variant = "poisoned_"; break;
                case WITHERED: variant = "withered_"; break;
                case ABSORBING: variant = "absorbing_"; break;
                case FROZEN: variant = "frozen_"; break;
                case NORMAL:
                default: variant = ""; break;
            }
        }
        String path = hardcore
                ? "hud/heart/" + variant + "hardcore_full"
                : "hud/heart/" + variant + "full";
        return Identifier.withDefaultNamespace(path);
    }

    /** Widest row width (icon + text) + padding — the overlay box width. */
    private static int blockWidth(net.minecraft.client.gui.Font font, HudEngine.Block block) {
        int w = 0;
        for (HudEngine.Row row : block.rows) {
            w = Math.max(w, HudEditLogic.rowWidth(font, row));
        }
        return w + HudLayout.PAD * 2;
    }

    /** Stacked row heights + padding — the overlay box height. */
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
     * Submits a ChatHeads player head at chat-local (x, y) into the 26.2
     * extraction pipeline. No-op on null input; callers resolve the skin
     * through {@link ChatHeads} (gated on the {@code chatheads} feature
     * flag), so a disabled feature never reaches this call with a skin.
     */
    public static void drawChatHead(net.minecraft.client.gui.GuiGraphicsExtractor extractor,
            net.minecraft.world.entity.player.PlayerSkin skin, int x, int y, int size) {
        if (extractor == null || skin == null) return;
        net.minecraft.client.gui.components.PlayerFaceExtractor.extractRenderState(extractor, skin, x, y, size);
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
     * Suite painter primitive: filled rectangle through the 26.2 extraction
     * pipeline. The graphics object is the lane's
     * {@code GuiGraphicsExtractor}; anything else is ignored.
     */
    public static void uiFill(Object gfx, int x1, int y1, int x2, int y2, int argb) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.fill(x1, y1, x2, y2, argb);
        }
    }

    /**
     * Suite painter primitive: clips everything drawn before the matching
     * {@link #uiScissorEnd} to a rectangle. The server-list button column uses it
     * so buttons scrolled past the list edge do not paint over the header or
     * footer. Scissors nest, so every call needs exactly one end call.
     */
    public static void uiScissor(Object gfx, int x1, int y1, int x2, int y2) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.enableScissor(x1, y1, x2, y2);
        }
    }

    /** Suite painter primitive: ends the scissor opened by {@link #uiScissor}. */
    public static void uiScissorEnd(Object gfx) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.disableScissor();
        }
    }

    /** Suite painter primitive: vertical gradient rectangle. */
    public static void uiFillGradient(Object gfx, int x1, int y1, int x2, int y2,
            int argbTop, int argbBottom) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.fillGradient(x1, y1, x2, y2, argbTop, argbBottom);
        }
    }

    /** Suite painter primitive: 1 px rectangle outline. */
    public static void uiOutline(Object gfx, int x, int y, int w, int h, int argb) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.outline(x, y, w, h, argb);
        }
    }

    /** Rounded translucent fallback for lanes without the RenderPearl Liquid Glass pass. */
    public static void uiLiquidGlass(Object gfx, int x, int y, int w, int h,
            int radiusPx, int tintArgb, float blur, float refract, float dispersion, int rimArgb) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) || w <= 0 || h <= 0) {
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
            extractor.fill(x + 2, y, x + w - 2, y + 1, tintArgb);
            extractor.fill(x + 1, y + 1, x + w - 1, y + 2, tintArgb);
            extractor.fill(x, y + 2, x + w, y + h - 2, tintArgb);
            extractor.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, tintArgb);
            extractor.fill(x + 2, y + h - 1, x + w - 2, y + h, tintArgb);
            extractor.fill(x + 2, y, x + w - 2, y + 1, rim);
            extractor.fill(x, y + 2, x + 1, y + h - 2, sideRim);
            extractor.fill(x + w - 1, y + 2, x + w, y + h - 2, sideRim);
            extractor.fill(x + 2, y + h - 1, x + w - 2, y + h, bottomRim);
        } else {
            extractor.fill(x, y, x + w, y + h, tintArgb);
            extractor.outline(x, y, w, h, rim);
        }
    }

    /** Suite painter primitive: left-aligned text. */
    public static void uiText(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int x, int y, int argb, boolean shadow) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor && font != null
                && text != null) {
            extractor.text(font, text, x, y, argb, shadow);
        }
    }

    /**
     * Suite painter primitive: text centred on {@code cx}. The extractor's
     * centred variant carries no shadow flag, so the shadow is an offset
     * darkened copy, matching the vanilla shadow tone.
     */
    public static void uiTextCentered(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int cx, int y, int argb, boolean shadow) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor)
                || font == null || text == null) {
            return;
        }
        if (shadow) {
            int shadowArgb = (argb & 0xFCFCFC) >> 2 | 0xFF000000;
            extractor.centeredText(font, text, cx + 1, y + 1, shadowArgb);
        }
        extractor.centeredText(font, text, cx, y, argb);
    }

    /**
     * Suite painter primitive: left-aligned text with a horizontal
     * per-character gradient (light left, deep right). Drawn one code point
     * at a time through the 26.2 extraction pipeline; anything else is
     * ignored. Plain {@code Component.getString()} text: gold labels carry
     * no inline formatting, so no style runs are lost.
     */
    public static void uiTextGradient(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int x, int y,
            int argbLeft, int argbRight, boolean shadow) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor)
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
            extractor.text(font, net.minecraft.network.chat.Component.literal(ch),
                    cx, y, color, shadow);
            cx += w;
            i += Character.charCount(cp);
        }
    }

    /**
     * Suite painter primitive: gradient text centred on {@code cx}. Same
     * per-character interpolation as {@link #uiTextGradient}; the shadow, if
     * any, is drawn per character by the extractor.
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
     * Suite painter primitive: blits the UV window ({@code u0},{@code v0})–
     * ({@code u1},{@code v1}) of a standalone texture onto the rectangle at
     * ({@code x},{@code y}) sized {@code w}×{@code h}.
     *
     * <p>Vanilla's {@code blit(Identifier, x0, y0, x1, y1, …)} takes its four
     * floats as <b>u0, u1, v0, v1</b> (verified in the 26.2 bytecode: they go
     * straight into {@code BlitRenderState(u0, u1, v0, v1)}), not as two
     * corners; passing {@code 0,0,1,1} collapses the quad onto one texel.
     */
    public static void uiBlitUv(Object gfx, Identifier id, int x, int y, int w, int h,
            float u0, float v0, float u1, float v1) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor && id != null) {
            extractor.blit(id, x, y, x + w, y + h, u0, u1, v0, v1);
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
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor && spriteId != null
                && (argb >>> 24) != 0) {
            extractor.blitSprite(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED,
                    spriteId, x, y, w, h, argb);
        }
    }

    /** Pushes a sub-pixel translation onto the pose stack; pair with {@link #uiPop}. */
    public static void uiPush(Object gfx, float dx, float dy) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.pose().pushMatrix();
            extractor.pose().translate(dx, dy);
        }
    }

    /** Rotates the current pose by {@code radians} (clockwise on screen); use inside {@link #uiPush}. */
    public static void uiRotate(Object gfx, float radians) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.pose().rotate(radians);
        }
    }

    /** Starts a new GUI stratum: everything drawn after it lands above what came before, text included. */
    public static void uiNextLayer(Object gfx) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.nextStratum();
        }
    }

    /** Pops the pose pushed by {@link #uiPush}. */
    public static void uiPop(Object gfx) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor) {
            extractor.pose().popMatrix();
        }
    }

    /**
     * Queues a vanilla tooltip for this frame at the mouse position. Split
     * through the font so {@code \n} starts a new line and long text wraps.
     */
    public static void uiTooltip(Object gfx, net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component text, int mouseX, int mouseY) {
        if (gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor && font != null
                && text != null) {
            extractor.setTooltipForNextFrame(font.split(text, 220), mouseX, mouseY);
        }
    }

    /**
     * Suite painter primitive: plain-{@code String} wordmark with a
     * horizontal per-character gradient (light left, deep right), drawn
     * scaled about ({@code x}, {@code y}) with a hard {@code shadowArgb} shadow one
     * game pixel down-right
     * through the 26.2 extraction pipeline. Anything else is ignored.
     */
    public static void uiTextScaledGradient(Object gfx, net.minecraft.client.gui.Font font,
            String text, int x, int y, float scale, int argbLeft, int argbRight, int shadowArgb) {
        if (!(gfx instanceof net.minecraft.client.gui.GuiGraphicsExtractor extractor)
                || font == null || text == null || text.isEmpty()) {
            return;
        }
        extractor.pose().pushMatrix();
        extractor.pose().translate(x, y);
        extractor.pose().scale(scale, scale);
        net.minecraft.network.chat.Component line = net.minecraft.network.chat.Component.literal(text);
        // Hard shadow one game pixel down-right in the given colour (the site's
        // purple title shadow), instead of vanilla's darkened-text shadow.
        uiTextGradient(extractor, font, line, 1, 1, shadowArgb, shadowArgb, false);
        uiTextGradient(extractor, font, line, 0, 0, argbLeft, argbRight, false);
        extractor.pose().popMatrix();
    }

    /**
     * Version-divergent main-menu navigation targets: {@code "selectWorld"},
     * {@code "joinMultiplayer"} and {@code "accessibility"}. Any other key
     * returns {@code null}.
     */
    public static Screen menuTarget(Minecraft minecraft, Screen back, String which) {
        if (which == null) return null;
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
        return minecraft != null && minecraft.gameRenderer != null
                ? minecraft.gameRenderer.mainRenderTarget() : null;
    }

    /**
     * True when the render path follows {@code Window.setWidth/setHeight} each
     * frame (26.x: {@code GameRenderer.render} resizes the main target from the
     * extracted window state), which agent custom-size captures rely on.
     */
    public static boolean supportsSizedCapture() {
        return true;
    }

    /** F1 state: true when the HUD is hidden (26.x keeps it on {@code Gui.hud}). */
    public static boolean hudHidden(Minecraft minecraft) {
        return minecraft.gui.hud.isHidden();
    }

    public static void setHudHidden(Minecraft minecraft, boolean hidden) {
        if (minecraft.gui.hud.isHidden() != hidden) minecraft.gui.hud.toggle();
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
