package es.spectral.menu.ui;

import java.util.List;

import net.minecraft.client.Minecraft;

import es.spectral.menu.Compat;
import es.spectral.menu.TitleMenu;
import es.spectral.menu.agent.AgentScreenExtras;
import es.spectral.menu.agent.AgentWidget;

/**
 * Espectral replacement for the vanilla title screen (1.15.2 & 1.16.5).
 */
public class EspectralTitleScreen extends BaseSuiteScreen implements AgentScreenExtras {

    private final TitleMenu menu = new TitleMenu(Minecraft.getInstance(), this);

    public EspectralTitleScreen() {
        super(Compat.translatable("espectral.menu.title"));
    }

    @Override
    protected void init() {
        super.init();
        menu.init(this.width, this.height);
    }

    @Override
    protected void paintBeforeWidgets(Object gfx, int mouseX, int mouseY, float delta) {
        menu.render(gfx, this.font, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (menu.mouseClicked(mx, my, button)) {
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (menu.keyPressed(keyCode, modifiers)) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public List<AgentWidget> agentWidgets() {
        return menu.agentWidgets();
    }
}
