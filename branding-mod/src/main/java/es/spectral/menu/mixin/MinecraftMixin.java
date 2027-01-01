package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.EspectralClient;
import es.spectral.menu.EmoteEngine;
import es.spectral.menu.HudEngine;
import es.spectral.menu.MacroEngine;
import es.spectral.menu.media.MediaPlayer;
import es.spectral.menu.SkinModelCache;
import es.spectral.menu.SuiteShortcut;
import es.spectral.menu.ZoomEngine;

/**
 * Hooks into Minecraft.tick() to handle the Right Shift GUI keybind, native
 * zoom, macro triggers, visual-feature transition logs, and the live
 * launcher-patch config reload.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    /** Tick counter for throttling the launcher-patch config reload. */
    private int espectral$tickCount;
    /** Invisible AOT training run: close cleanly once the loading overlay finishes. */
    private static final boolean AOT_TRAINING = System.getProperty("espectral.aot-training") != null;
    private boolean espectral$aotStopRequested;
    private boolean espectral$bgPrewarmed;

    @Inject(method = "tick()V", at = @At("TAIL"))
    private void espectral$onClientTick(CallbackInfo ci) {
        Minecraft minecraft = (Minecraft) (Object) this;
        if (AOT_TRAINING) {
            // LoadingOverlay stays active through Sound engine started + atlas creation;
            // once it clears and the menu screen is live, stop cleanly so the JVM dumps game.aot.
            if (!espectral$aotStopRequested
                    && !es.spectral.menu.Compat.isOverlayActive(minecraft)
                    && es.spectral.menu.Compat.getScreen(minecraft) != null) {
                espectral$aotStopRequested = true;
                minecraft.stop();
            }
            return;
        }
        if (!espectral$bgPrewarmed) {
            espectral$bgPrewarmed = true;
            es.spectral.menu.MenuBackground.request(minecraft);
        }
        EspectralClient.ensureClientKeyRegistered();
        SuiteShortcut.onClientTick(minecraft);
        ZoomEngine.getInstance().onTick(minecraft);
        MacroEngine.getInstance().onTick(minecraft);
        HudEngine.getInstance().onTick(minecraft);
        EmoteEngine.getInstance().onClientTick(minecraft);
        es.spectral.menu.ui.MenuSkin.onClientTick(minecraft);
        es.spectral.menu.ui.MenuBall.get().onClientTick(minecraft);
        MediaPlayer.get().onClientTick(minecraft);
        es.spectral.menu.localserver.LocalServerSession.onClientTick(minecraft);
        espectral$pollMediaKeys();
        // Launcher PATCH writes the config file while the game runs; pick it
        // up live without hammering the disk. A reload right after our own
        // screen-save just re-reads identical content (harmless).
        if ((espectral$tickCount++ % 20) == 0) {
            ClientConfig.getInstance().maybeReload();
        }
    }

    /** Transport keys: polled here so they work in every screen and in game. */
    private void espectral$pollMediaKeys() {
        if (EspectralClient.MEDIA_PLAY_KEY == null) {
            return;
        }
        while (EspectralClient.MEDIA_PLAY_KEY.consumeClick()) {
            MediaPlayer.get().togglePlayPause();
        }
        while (EspectralClient.MEDIA_NEXT_KEY.consumeClick()) {
            MediaPlayer.get().next();
        }
        while (EspectralClient.MEDIA_PREV_KEY.consumeClick()) {
            MediaPlayer.get().previous();
        }
    }

    /**
     * Agent relay housekeeping (expiring key leases, the F8 pause sample,
     * starting the relay thread). One volatile read when agent mode is off.
     */
    @Inject(method = "tick()V", at = @At("TAIL"))
    private void espectral$agentTick(CallbackInfo ci) {
        es.spectral.menu.agent.AgentTick.onClientTick((Minecraft) (Object) this);
    }

    /**
     * Leaving a server or world. Drops baked 3D Skin Layers voxel models
     * (they rebuild lazily on the next join) and logs the marker the
     * launcher watches to put Discord presence back to "main menu"
     * ({@code PRESENCE_MENU_MARKER} in routes/launch.mjs — keep in sync).
     * The 2-arg overload delegates to this 3-arg one in both supported
     * versions, so a single hook covers every leave/kick path.
     */
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("TAIL"))
    private void espectral$onDisconnect(net.minecraft.client.gui.screens.Screen screen,
            boolean showDisconnectScreen, boolean teleporting, CallbackInfo ci) {
        es.spectral.menu.localserver.LocalServerSession.onDisconnect();
        SkinModelCache.clear();
        org.slf4j.LoggerFactory.getLogger("espectral-client").info("[espectral] presence: menu");
    }

    @Inject(method = "reloadResourcePacks()Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"))
    private void espectral$onReloadResources(
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.concurrent.CompletableFuture<Void>> cir) {
        es.spectral.menu.Compat.onResourceReload();
    }

    @Inject(method = "close()V", at = @At("HEAD"))
    private void espectral$onClose(CallbackInfo ci) {
        es.spectral.menu.Compat.onClientClose();
    }
}
