package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;

import es.spectral.menu.ui.SuiteConfirmScreen;
import es.spectral.menu.ui.SuitePainter;
import es.spectral.menu.ui.SuiteScreen;
import es.spectral.menu.ui.SuiteSheet;

/**
 * 26.4: paints the dark-glass Suite backdrop behind widgets by tailing the
 * 1-arg {@code extractBackground(GuiGraphicsExtractor)} on {@code Screen} and
 * {@code TitleScreen}.
 */
@Mixin({Screen.class, TitleScreen.class})
public abstract class ScreenBackgroundMixin {

    @Inject(
            method = "extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At("TAIL")
    )
    private void espectral$paintSuiteBackdrop(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        Screen screen = (Screen) (Object) this;
        Minecraft minecraft = Minecraft.getInstance();
        Font font = minecraft != null ? minecraft.font : null;
        if (font == null) return;
        Object self = this;
        if (self instanceof SuiteScreen suite) {
            SuitePainter.paintSuite(gfx, suite, screen.width, screen.height, font);
        } else if (self instanceof SuiteSheet sheet) {
            sheet.paintSheet(gfx, screen.width, screen.height, font);
        } else if (self instanceof SuiteConfirmScreen confirm) {
            SuitePainter.paintConfirm(gfx, confirm, screen.width, screen.height, font);
        } else if (self instanceof TitleScreen) {
            SuitePainter.paintTitle(gfx, screen.width, screen.height, font);
        }
    }
}
