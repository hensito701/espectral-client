package es.spectral.menu.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;

/**
 * 1.16.5 base class for all shared Suite screens. Bridges the 1.16.5
 * {@code PoseStack}-based {@code render} signature to version-neutral hooks.
 */
public abstract class BaseSuiteScreen extends Screen {

    protected final List<TextLabel> suiteLabels = new ArrayList<>();
    protected final Map<AbstractWidget, Component> suiteTooltips = new HashMap<>();

    protected BaseSuiteScreen(Component title) {
        super(title);
    }

    protected void clearSuiteWidgets() {
        this.buttons.clear();
        this.children.clear();
        this.suiteLabels.clear();
        this.suiteTooltips.clear();
    }

    protected <T extends AbstractWidget> T addSuiteWidget(T widget) {
        return this.addButton(widget);
    }

    protected TextLabel addLabel(int x, int y, int w, int h, Component text, boolean centered) {
        TextLabel label = new TextLabel(x, y, w, h, text, centered);
        this.suiteLabels.add(label);
        return label;
    }

    protected void setTooltip(AbstractWidget widget, Component tip) {
        if (widget == null) return;
        if (tip == null) {
            this.suiteTooltips.remove(widget);
        } else {
            this.suiteTooltips.put(widget, tip);
        }
    }

    protected void rebuildSuiteWidgets() {
        this.clearSuiteWidgets();
        this.init();
    }

    protected void paintBeforeWidgets(Object gfx, int mouseX, int mouseY, float delta) {
        if (this instanceof SuiteSheet) {
            if (MenuSkin.outOfWorld()) {
                MenuSkin.paintBackdrop(gfx, this.width, this.height);
            }
            ((SuiteSheet) this).paintSheet(gfx, this.width, this.height, this.font);
        }
    }

    protected void paintAfterWidgets(Object gfx, int mouseX, int mouseY, float delta) {
        for (int i = 0; i < this.suiteLabels.size(); i++) {
            this.suiteLabels.get(i).paint(gfx, this.font);
        }
        for (Map.Entry<AbstractWidget, Component> entry : this.suiteTooltips.entrySet()) {
            AbstractWidget w = entry.getKey();
            if (w.visible && w.isHovered()) {
                Compat.uiTooltip(gfx, this.font, entry.getValue(), mouseX, mouseY);
                break;
            }
        }
    }

    @Override
    public void render(PoseStack poseStack, int mouseX, int mouseY, float delta) {
        this.paintBeforeWidgets(poseStack, mouseX, mouseY, delta);
        super.render(poseStack, mouseX, mouseY, delta);
        this.paintAfterWidgets(poseStack, mouseX, mouseY, delta);
    }
}
