package es.spectral.menu.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import es.spectral.menu.TitleMenu;

/**
 * 26.4 Espectral main menu: {@code extractRenderState} and
 * {@code extractBackground} take only {@link GuiGraphicsExtractor}, which now
 * carries {@code mouseX()}/{@code mouseY()}/{@code partialTicks()}.
 */
public class EspectralTitleScreen extends Screen implements es.spectral.menu.agent.AgentScreenExtras {

    private final TitleMenu menu = new TitleMenu(Minecraft.getInstance(), this);

    public EspectralTitleScreen() {
        super(Component.translatable("espectral.menu.title"));
    }

    @Override
    protected void init() {
        super.init();
        menu.init(this.width, this.height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor gfx) {
        menu.render(gfx, this.font, gfx.mouseX(), gfx.mouseY(), gfx.partialTicks());
        super.extractRenderState(gfx);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor gfx) {
        // Suppress the vanilla panorama/dirt; menu.render draws our background.
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean dbl) {
        if (menu.mouseClicked(event.x(), event.y(), event.button())) return true;
        return super.mouseClicked(event, dbl);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (menu.keyPressed(event.key(), event.modifiers())) return true;
        return super.keyPressed(event);
    }

    /** The title screen is the root: Esc must not close it (vanilla parity). */
    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** Agent view of the hand-painted menu buttons (see TitleMenu). */
    @Override
    public java.util.List<es.spectral.menu.agent.AgentWidget> agentWidgets() {
        return menu.agentWidgets();
    }
}
