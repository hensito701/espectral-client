package es.spectral.menu;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.cosmetics.Cosmetics;
import es.spectral.menu.ui.SuiteConfirmScreen;
import es.spectral.menu.ui.SuiteScreen;
import es.spectral.menu.ui.SuiteTheme;

/**
 * Top-right action row for fallback title screen integration.
 */
public final class EspectralMenu {

    private EspectralMenu() {}

    public static List<Button> buttons(final Screen screen) {
        final Minecraft minecraft = Minecraft.getInstance();
        int rowX = SuiteTheme.actionRowX(screen.width);
        int y = SuiteTheme.ACTION_Y;
        List<Button> out = new ArrayList<>(2);
        out.add(Compat.button(rowX, y, SuiteTheme.ACTION_CLIENT_W, 20,
                Cosmetics.suiteLabel("espectral.title.client"),
                new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.open(minecraft, new SuiteScreen(screen));
                    }
                }));
        out.add(Compat.button(rowX + SuiteTheme.ACTION_CLIENT_W + SuiteTheme.GAP, y,
                SuiteTheme.ACTION_SUPPORT_W, 20,
                Compat.styled(Compat.translatable("espectral.title.support"), SuiteTheme.accentFormat()),
                new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.open(minecraft, SuiteConfirmScreen.support(screen));
                    }
                }));
        return out;
    }
}
