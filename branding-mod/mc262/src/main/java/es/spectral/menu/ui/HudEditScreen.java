package es.spectral.menu.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;
import es.spectral.menu.HudEditLogic;
import es.spectral.menu.HudEngine;
import es.spectral.menu.HudLayout;

/**
 * 26.2 drag-to-move editor for the HUD overlay blocks (fpsping, coords,
 * healthstatus, armorstatus, potionstatus).
 *
 * <p>Shows every overlay as a draggable box (live content in a world, a
 * sample line otherwise) over a dimmed backdrop. Dragging updates the stored
 * position via {@link HudLayout}; a Reset button returns all blocks to their
 * default anchors. Esc / Done returns to the parent screen.
 *
 * <p>26.2 renders screens through {@code extractRenderState} and reports
 * mouse input as {@link MouseButtonEvent} records — the shared logic lives in
 * {@link HudEditLogic} so this class only adapts the version-specific API.
 */
public class HudEditScreen extends Screen {

    private final Screen parent;
    private final HudEditLogic logic = new HudEditLogic();

    public HudEditScreen(Screen parent) {
        super(Component.translatable("espectral.hudedit.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        super.init();
        logic.rebuild(this.minecraft, this.font, this.width, this.height);
        int btnW = 90;
        int y = this.height - 26;
        this.addRenderableWidget(Button.builder(
                Component.translatable("espectral.hudedit.reset"),
                b -> logic.resetAll(this.minecraft, this.font, this.width, this.height))
                .bounds(this.width / 2 - btnW - 4, y, btnW, 20).build());
        this.addRenderableWidget(Button.builder(
                Component.translatable("espectral.hudedit.done"),
                b -> onClose())
                .bounds(this.width / 2 + 4, y, btnW, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor extractor, int mouseX, int mouseY, float delta) {
        es.spectral.menu.HudTheme hudTheme = es.spectral.menu.HudTheme.current();
        extractor.fill(0, 0, this.width, this.height, hudTheme.isLiquidGlass() ? 0x16000000 : 0x60000000);
        for (HudEditLogic.EditBlock b : logic.blocks()) {
            boolean hot = b == logic.dragging() || b.contains(mouseX, mouseY);
            if (hudTheme.isLiquidGlass()) {
                int radius = Math.min(9, Math.max(5, b.h / 3));
                Compat.uiLiquidGlass(extractor, b.x, b.y, b.w, b.h, radius, hudTheme.fill, 0.36f, 13.5f, 3.2f,
                        hot ? hudTheme.outlineHot : hudTheme.frame);
            } else {
                extractor.fill(b.x, b.y, b.x + b.w, b.y + b.h,
                        hudTheme.hasFill() ? hudTheme.fill : 0x80000000);
                int outline = hot ? hudTheme.outlineHot : hudTheme.outlineIdle;
                extractor.fill(b.x, b.y, b.x + b.w, b.y + 1, outline);
                extractor.fill(b.x, b.y + b.h - 1, b.x + b.w, b.y + b.h, outline);
                extractor.fill(b.x, b.y, b.x + 1, b.y + b.h, outline);
                extractor.fill(b.x + b.w - 1, b.y, b.x + b.w, b.y + b.h, outline);
            }
            int rowTop = b.y + HudLayout.PAD;
            for (HudEngine.Row row : b.rows) {
                int rowH = HudEditLogic.rowHeight(row);
                int iconW = 0;
                if (row.icon != null) {
                    int size = row.icon.size();
                    Compat.drawIcon(extractor, this.minecraft, row.icon,
                            b.x + HudLayout.PAD, rowTop + (rowH - size) / 2);
                    iconW = size + 3;
                }
                extractor.text(this.font, row.text,
                        b.x + HudLayout.PAD + iconW, rowTop + (rowH - 9) / 2,
                        hudTheme.text, hudTheme.shadow);
                rowTop += rowH;
            }
            if (es.spectral.menu.media.MediaHudCard.FEATURE_ID.equals(b.id)) {
                es.spectral.menu.media.MediaHudCard.drawContents(extractor, this.minecraft, b.x, b.y);
            }
            int labelW = this.font.width(b.label);
            int labelX = b.x;
            int labelY = b.y - 10;
            boolean aboveBlocked = labelY < 2;
            if (!aboveBlocked) {
                for (HudEditLogic.EditBlock other : logic.blocks()) {
                    if (other != b && b.x < other.x + other.w && b.x + labelW > other.x
                            && labelY < other.y + other.h && labelY + 9 > other.y) {
                        aboveBlocked = true;
                        break;
                    }
                }
            }
            if (aboveBlocked) {
                labelY = b.y + (b.h - 8) / 2;
                labelX = b.x + b.w + 5 + labelW <= this.width - 2
                        ? b.x + b.w + 5
                        : Math.max(2, b.x - labelW - 5);
            }
            extractor.text(this.font, b.label, labelX, labelY, hudTheme.label, hudTheme.isLiquidGlass());
        }
        // Hint line.
        extractor.centeredText(this.font,
                Component.translatable("espectral.hudedit.hint"),
                this.width / 2, this.height - 44, 0xFFCCCCCC);
        super.extractRenderState(extractor, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT && logic.mouseDown(event.x(), event.y())) {
            return true;
        }
        if (event.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT && logic.resetAt(event.x(), event.y(), this.minecraft, this.font, this.width, this.height)) {
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (logic.isDragging()) {
            logic.mouseMove(event.x(), event.y());
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (logic.isDragging()) {
            logic.mouseUp(this.width, this.height);
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreenAndShow(parent);
    }
}
