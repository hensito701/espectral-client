package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelSummary;

import es.spectral.menu.Compat;
import es.spectral.menu.localserver.LocalServerBridge;
import es.spectral.menu.localserver.LocalServerConnectingScreen;
import es.spectral.menu.localserver.LocalServerEulaScreen;
import es.spectral.menu.localserver.LocalServerSession;

/**
 * Intercepts {@link WorldSelectionList.WorldListEntry#joinWorld()} when the
 * player chose BeichenMC or Calcite on {@code SelectWorldScreen}, routing the
 * world launch through Espectral Client's local server supervisor.
 */
@Mixin(WorldSelectionList.WorldListEntry.class)
public abstract class WorldListEntryJoinMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private Screen screen;

    @Shadow
    @Final
    private LevelSummary summary;

    @Inject(method = "joinWorld()V", at = @At("HEAD"), cancellable = true)
    private void espectral$maybeJoinViaLocalServer(CallbackInfo ci) {
        String engine = LocalServerSession.selectedEngine();
        if (LocalServerSession.ENGINE_VANILLA.equals(engine) || !LocalServerBridge.configured()) {
            return;
        }
        if (this.summary == null || this.summary.isLocked() || this.summary.isDisabled()) {
            return;
        }
        ci.cancel();

        WorldSelectionList.WorldListEntry self = (WorldSelectionList.WorldListEntry) (Object) this;
        Runnable fallbackVanilla = () -> {
            LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_VANILLA, true);
            self.joinWorld();
        };

        String mcVersion = SharedConstants.getCurrentVersion().id();
        String worldId = this.summary.getLevelId();
        String worldName = this.summary.getLevelName();
        int renderDist = this.minecraft.options.renderDistance().get();
        int simDist = this.minecraft.options.simulationDistance().get();

        LocalServerBridge.Status status = LocalServerBridge.status();
        String displayName = LocalServerSession.ENGINE_BEICHENMC.equals(engine) ? "BeichenMC" : "Calcite";

        if (!LocalServerBridge.reachable() || status == null) {
            Compat.open(this.minecraft, new LocalServerConnectingScreen(
                    this.screen, engine, displayName, worldId, worldName,
                    mcVersion, renderDist, simDist, false,
                    Component.translatable("espectral.localserver.tooltip.offline").getString(),
                    fallbackVanilla));
            return;
        }

        LocalServerBridge.BackendInfo info = status.findBackend(engine);
        if (info != null && info.name() != null) {
            displayName = info.name();
        }
        if (info != null && !info.compatible()) {
            String why = info.reason() != null
                    ? info.reason()
                    : Component.translatable("espectral.localserver.err.incompatible", displayName, mcVersion)
                            .getString();
            Compat.open(this.minecraft, new LocalServerConnectingScreen(
                    this.screen, engine, displayName, worldId, worldName,
                    mcVersion, renderDist, simDist, false,
                    why, fallbackVanilla));
            return;
        }

        if (!status.eulaAccepted()) {
            Compat.open(this.minecraft, new LocalServerEulaScreen(
                    this.screen, engine, displayName, worldId, worldName,
                    mcVersion, renderDist, simDist, fallbackVanilla));
            return;
        }

        Compat.open(this.minecraft, new LocalServerConnectingScreen(
                this.screen, engine, displayName, worldId, worldName,
                mcVersion, renderDist, simDist, false, null, fallbackVanilla));
    }
}
