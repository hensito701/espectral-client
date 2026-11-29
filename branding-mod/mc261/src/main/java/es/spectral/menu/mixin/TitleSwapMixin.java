package es.spectral.menu.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** 26.1-26.1.2: swaps the vanilla title screen via Minecraft#setScreen. */
@Mixin(Minecraft.class)
public abstract class TitleSwapMixin {
    @ModifyVariable(
            method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V",
            at = @At("HEAD"),
            argsOnly = true
    )
    private static Screen espectral$swap(Screen s) {
        return (s instanceof net.minecraft.client.gui.screens.TitleScreen)
                ? new es.spectral.menu.ui.EspectralTitleScreen()
                : s;
    }
}
