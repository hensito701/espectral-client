package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

/** 26.4 agent paused chip paint hook (1-arg {@code extractRenderState}). */
@Mixin(Screen.class)
public abstract class AgentHudMixin {

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
            at = @At("TAIL")
    )
    private void espectral$agentHud(GuiGraphicsExtractor gfx, CallbackInfo ci) {
        if (!es.spectral.menu.agent.AgentRuntime.enabled()) return;
        Minecraft minecraft = Minecraft.getInstance();
        es.spectral.menu.agent.AgentHud.render(gfx, minecraft != null ? minecraft.font : null);
    }
}
