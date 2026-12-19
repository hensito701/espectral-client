package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.platform.Window;

import es.spectral.menu.agent.AgentRuntime;

/** 26.4 creates the SDL window hidden, then explicitly shows it later in startup. */
@Mixin(Window.class)
public abstract class AgentHiddenWindowMixin {

    @Inject(method = "show()V", at = @At("HEAD"), cancellable = true)
    private void espectral$keepWindowHidden(CallbackInfo ci) {
        // Leave Minecraft.showWindow's event pump, framebuffer update and first frame intact.
        if (AgentRuntime.hidden() || System.getProperty("espectral.aot-training") != null) {
            ci.cancel();
        }
    }
}
