package es.spectral.menu.ui;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.Compat;
import es.spectral.menu.HudEditLogic;
import es.spectral.menu.HudEngine;
import es.spectral.menu.HudLayout;
import es.spectral.menu.HudTheme;
import es.spectral.menu.media.MediaHudCard;

/**
 * Drag-to-move editor for all HUD overlay blocks.
 */
public class HudEditScreen extends BaseSuiteScreen {

    private final Screen parent;
    private final HudEditLogic logic = new HudEditLogic();

    public HudEditScreen(Screen parent) {
        super(Compat.translatable("espectral.hudedit.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        super.init();
        this.clearSuiteWidgets();
        logic.rebuild(this.minecraft, this.font, this.width, this.height);
        int btnW = 90;
        int y = this.height - 26;
        this.addSuiteWidget(Compat.button(this.width / 2 - btnW - 4, y, btnW, 20,
                Compat.translatable("espectral.hudedit.reset"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        logic.resetAll(HudEditScreen.this.minecraft, HudEditScreen.this.font,
                                HudEditScreen.this.width, HudEditScreen.this.height);
                    }
                }));
        this.addSuiteWidget(Compat.button(this.width / 2 + 4, y, btnW, 20,
                Compat.translatable("espectral.hudedit.done"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        HudEditScreen.this.onClose();
                    }
                }));
    }

    @Override
    protected void paintBeforeWidgets(Object gfx, int mouseX, int mouseY, float delta) {
        if (MenuSkin.outOfWorld()) {
            MenuSkin.paintBackdrop(gfx, this.width, this.height);
        }
        HudTheme hudTheme = HudTheme.current();
        Compat.uiFill(gfx, 0, 0, this.width, this.height, hudTheme.isLiquidGlass() ? 0x16000000 : 0x60000000);
        for (HudEditLogic.EditBlock b : logic.blocks()) {
            boolean hot = b == logic.dragging() || b.contains(mouseX, mouseY);
            if (hudTheme.isLiquidGlass()) {
                int radius = Math.min(9, Math.max(5, b.h / 3));
                Compat.uiLiquidGlass(gfx, b.x, b.y, b.w, b.h, radius, hudTheme.fill, 0.36f, 13.5f, 3.2f,
                        hot ? hudTheme.outlineHot : hudTheme.frame);
                if (hot) {
                    Compat.uiOutline(gfx, b.x - 1, b.y - 1, b.w + 2, b.h + 2, hudTheme.outlineHot);
                }
            } else {
                Compat.uiFill(gfx, b.x, b.y, b.x + b.w, b.y + b.h,
                        hudTheme.hasFill() ? hudTheme.fill : 0x80000000);
                int outline = hot ? hudTheme.outlineHot : hudTheme.outlineIdle;
                Compat.uiOutline(gfx, b.x, b.y, b.w, b.h, outline);
            }
            int rowTop = b.y + HudLayout.PAD;
            for (HudEngine.Row row : b.rows) {
                int rowH = HudEditLogic.rowHeight(row);
                int iconW = 0;
                if (row.icon != null) {
                    int iconSize = row.icon.size();
                    Compat.drawIcon(gfx, this.minecraft, row.icon,
                            b.x + HudLayout.PAD, rowTop + (rowH - iconSize) / 2);
                    iconW = iconSize + 3;
                }
                int textY = rowTop + (rowH - 9) / 2;
                Compat.uiText(gfx, this.font, Compat.literal(row.text), b.x + HudLayout.PAD + iconW, textY,
                        hudTheme.text, hudTheme.shadow);
                rowTop += rowH;
            }
            if (MediaHudCard.FEATURE_ID.equals(b.id)) {
                MediaHudCard.drawContents(gfx, this.minecraft, b.x, b.y);
            }
            Compat.uiText(gfx, this.font, Compat.literal(b.label), b.x, b.y - 10, hudTheme.label, false);
        }
        Compat.uiTextCentered(gfx, this.font, Compat.translatable("espectral.hudedit.hint"),
                this.width / 2, this.height - 44, 0xFFCCCCCC, true);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && logic.mouseDown(mouseX, mouseY)) {
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                && logic.resetAt(mouseX, mouseY, this.minecraft, this.font, this.width, this.height)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (logic.isDragging()) {
            logic.mouseMove(mouseX, mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (logic.isDragging()) {
            logic.mouseUp(this.width, this.height);
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            Compat.open(mc, parent);
            return;
        }
        super.onClose();
    }
}
