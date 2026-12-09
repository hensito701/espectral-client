package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.reporting.DraftIconButton;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;
import es.spectral.menu.cosmetics.Cosmetics;
import es.spectral.menu.ui.SuiteConfirmScreen;
import es.spectral.menu.ui.SuiteScreen;
import es.spectral.menu.ui.SuiteTheme;

/**
 * 26.4: inserts the Espectral Client and Apoyar buttons into the Esc pause
 * menu above Disconnect. 26.4 removed {@code PauseScreen.disconnectButton} and
 * constructs the bottom full-width disconnect button as a {@link DraftIconButton},
 * so we locate it from {@code children()} instead of shadowing a field.
 */
@Mixin(PauseScreen.class)
public abstract class PauseScreenInitMixin extends Screen {

    private static final int FALLBACK_ROW_PITCH = 24;

    private PauseScreenInitMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("RETURN"))
    private void espectral$insertSuiteActions(CallbackInfo ci) {
        PauseScreen self = (PauseScreen) (Object) this;
        if (!self.showsPauseMenu()) {
            return;
        }
        Button disconnect = espectral$findDisconnectButton();
        if (disconnect == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        int dx = disconnect.getX();
        int dw = disconnect.getWidth();
        int dh = disconnect.getHeight();
        int dy = disconnect.getY();
        int pitch = espectral$rowPitch(disconnect, dy);
        this.addRenderableWidget(Button.builder(
                Cosmetics.suiteLabel("espectral.pause.client"),
                b -> Compat.open(minecraft, new SuiteScreen(this)))
                .bounds(dx, dy, dw, dh).build());
        this.addRenderableWidget(Button.builder(
                Component.translatable("espectral.pause.support").withStyle(SuiteTheme.accentFormat()),
                b -> Compat.open(minecraft, SuiteConfirmScreen.support(this)))
                .bounds(dx, dy + pitch, dw, dh).build());
        disconnect.setY(dy + 2 * pitch);
    }

    private Button espectral$findDisconnectButton() {
        Button fallback = null;
        for (GuiEventListener child : this.children()) {
            if (child instanceof DraftIconButton draft) {
                return draft;
            }
            if (child instanceof Button button && button.getWidth() >= 200) {
                if (fallback == null || button.getY() > fallback.getY()) {
                    fallback = button;
                }
            }
        }
        return fallback;
    }

    private int espectral$rowPitch(Button disconnect, int disconnectY) {
        int best = Integer.MIN_VALUE;
        for (GuiEventListener child : this.children()) {
            if (child instanceof Button button && button != disconnect) {
                int y = button.getY();
                if (y < disconnectY && y > best) {
                    best = y;
                }
            }
        }
        if (best == Integer.MIN_VALUE) {
            return FALLBACK_ROW_PITCH;
        }
        int pitch = disconnectY - best;
        return pitch > 0 ? pitch : FALLBACK_ROW_PITCH;
    }
}
