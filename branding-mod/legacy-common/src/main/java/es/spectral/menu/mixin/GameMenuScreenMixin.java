package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.Compat;
import es.spectral.menu.cosmetics.Cosmetics;
import es.spectral.menu.ui.SuiteConfirmScreen;
import es.spectral.menu.ui.SuiteScreen;
import es.spectral.menu.ui.SuiteTheme;

@Mixin(PauseScreen.class)
public abstract class GameMenuScreenMixin {

    @Inject(method = "init", at = @At("TAIL"))
    private void espectral$addPauseButtons(CallbackInfo ci) {
        final Screen self = (Screen) (Object) this;
        final Minecraft mc = Minecraft.getInstance();
        int rowX = SuiteTheme.actionRowX(self.width);
        int y = SuiteTheme.ACTION_Y;
        ScreenAddButtonInvoker inv = (ScreenAddButtonInvoker) this;
        inv.espectral$addButton(Compat.button(rowX, y, SuiteTheme.ACTION_CLIENT_W, 20,
                Cosmetics.suiteLabel("espectral.title.client"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.open(mc, new SuiteScreen(self));
                    }
                }));
        inv.espectral$addButton(Compat.button(rowX + SuiteTheme.ACTION_CLIENT_W + SuiteTheme.GAP, y,
                SuiteTheme.ACTION_SUPPORT_W, 20,
                Compat.styled(Compat.translatable("espectral.title.support"), SuiteTheme.accentFormat()),
                new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.open(mc, SuiteConfirmScreen.support(self));
                    }
                }));
    }
}
