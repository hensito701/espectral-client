package es.spectral.menu.ui;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;

/**
 * Two-button confirmation dialog for destructive or external Suite actions.
 */
public class SuiteConfirmScreen extends BaseSuiteScreen {

    public static final int PANEL_H = 132;

    private final Screen parent;
    private final String titleKey;
    private final String messageKey;
    private final Object[] messageArgs;
    private final String confirmKey;
    private final Runnable onConfirm;
    private List<String> messageLines = new ArrayList<>();

    public SuiteConfirmScreen(Screen parent, String titleKey, String messageKey,
            String confirmKey, Runnable onConfirm) {
        this(parent, titleKey, messageKey, confirmKey, onConfirm, new Object[0]);
    }

    public SuiteConfirmScreen(Screen parent, String titleKey, String messageKey,
            String confirmKey, Runnable onConfirm, Object... messageArgs) {
        super(Compat.translatable(titleKey));
        this.parent = parent;
        this.titleKey = titleKey;
        this.messageKey = messageKey;
        this.messageArgs = messageArgs != null ? messageArgs : new Object[0];
        this.confirmKey = confirmKey;
        this.onConfirm = onConfirm;
    }

    public static SuiteConfirmScreen support(Screen parent) {
        return new SuiteConfirmScreen(parent,
                "espectral.suite.support.title",
                "espectral.suite.support.message",
                "espectral.suite.support.confirm",
                new Runnable() {
                    @Override
                    public void run() {
                        Compat.openUri(SuiteScreen.SUPPORT_URL);
                    }
                },
                SuiteScreen.SUPPORT_URL);
    }

    public static SuiteConfirmScreen reset(SuiteScreen suite) {
        final Screen grandparent = suite != null ? suite.parentScreen() : null;
        return new SuiteConfirmScreen(suite,
                "espectral.suite.reset.title",
                "espectral.suite.reset.message",
                "espectral.suite.reset.confirm",
                new Runnable() {
                    @Override
                    public void run() {
                        ClientConfig.getInstance().resetFeaturesToDefaults();
                        Minecraft minecraft = Minecraft.getInstance();
                        if (minecraft != null) {
                            Compat.open(minecraft, new SuiteScreen(grandparent));
                        }
                    }
                });
    }

    public static int panelWidth(int screenWidth) {
        return Math.min(screenWidth - 32, 300);
    }

    public Component getTitleText() {
        return Compat.translatable(titleKey);
    }

    public Component getMessageText() {
        return Compat.translatable(messageKey, messageArgs);
    }

    public List<String> getMessageLines() {
        return messageLines;
    }

    @Override
    protected void init() {
        super.init();
        this.clearSuiteWidgets();
        int cw = panelWidth(this.width);
        this.messageLines = SuitePainter.wrap(getMessageText().getString(),
                this.font, cw - 2 * SuiteTheme.PAD);
        int cx = (this.width - cw) / 2;
        int cy = (this.height - PANEL_H) / 2;
        int bw = (cw - 2 * SuiteTheme.PAD - SuiteTheme.GAP) / 2;
        int by = cy + PANEL_H - SuiteTheme.PAD - SuiteTheme.FOOTER_H;
        this.addSuiteWidget(Compat.button(cx + SuiteTheme.PAD, by, bw, SuiteTheme.FOOTER_H,
                Compat.translatable(confirmKey), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        if (onConfirm != null) {
                            onConfirm.run();
                        }
                    }
                }));
        this.addSuiteWidget(Compat.button(cx + SuiteTheme.PAD + bw + SuiteTheme.GAP, by, bw, SuiteTheme.FOOTER_H,
                Compat.translatable("espectral.common.cancel"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteConfirmScreen.this.onClose();
                    }
                }));
    }

    @Override
    protected void paintBeforeWidgets(Object gfx, int mouseX, int mouseY, float delta) {
        if (MenuSkin.outOfWorld()) {
            MenuSkin.paintBackdrop(gfx, this.width, this.height);
        }
        SuitePainter.paintConfirm(gfx, this, this.width, this.height, this.font);
    }

    @Override
    public void onClose() {
        Minecraft minecraft = Minecraft.getInstance();
        if (parent != null && minecraft != null) {
            Compat.open(minecraft, parent);
            return;
        }
        super.onClose();
    }
}
