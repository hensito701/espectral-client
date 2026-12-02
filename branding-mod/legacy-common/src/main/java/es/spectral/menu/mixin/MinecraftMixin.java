package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;

import es.spectral.menu.ChatHeads;
import es.spectral.menu.ClientConfig;
import es.spectral.menu.EmoteEngine;
import es.spectral.menu.EspectralClient;
import es.spectral.menu.HudEngine;
import es.spectral.menu.MacroEngine;
import es.spectral.menu.SkinModelCache;
import es.spectral.menu.SuiteShortcut;
import es.spectral.menu.ZoomEngine;
import es.spectral.menu.agent.AgentFrames;
import es.spectral.menu.agent.AgentTick;
import es.spectral.menu.cosmetics.render.CosmeticsTick;
import es.spectral.menu.media.MediaPlayer;
import es.spectral.menu.ui.EspectralTitleScreen;
import es.spectral.menu.ui.MenuBall;
import es.spectral.menu.ui.MenuSkin;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Inject(method = "tick", at = @At("TAIL"))
    private void espectral$onTick(CallbackInfo ci) {
        Minecraft self = (Minecraft) (Object) this;
        EspectralClient.ensureClientKeyRegistered();
        ClientConfig.getInstance().maybeReload();
        SuiteShortcut.onClientTick(self);
        ZoomEngine.getInstance().onTick(self);
        HudEngine.getInstance().onTick(self);
        MacroEngine.getInstance().onTick(self);
        EmoteEngine.getInstance().onClientTick(self);
        MediaPlayer.get().onClientTick(self);
        MenuSkin.onClientTick(self);
        MenuBall.get().onClientTick(self);
        CosmeticsTick.onClientTick(self);
        AgentTick.onClientTick(self);
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void espectral$onFrameEnd(boolean renderLevel, CallbackInfo ci) {
        AgentFrames.onFrameEnd();
    }

    @Inject(method = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"))
    private void espectral$onClearLevel(Screen screen, CallbackInfo ci) {
        ChatHeads.clear();
        SkinModelCache.clear();
        CosmeticsTick.onDisconnect();
    }

    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void espectral$swapTitle(Screen screen, CallbackInfo ci) {
        Minecraft self = (Minecraft) (Object) this;
        if (screen instanceof TitleScreen && !(screen instanceof EspectralTitleScreen)) {
            self.setScreen(new EspectralTitleScreen());
            ci.cancel();
        }
    }
}
