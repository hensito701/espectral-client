package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.SharedConstants;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelSummary;

import es.spectral.menu.localserver.LocalServerBridge;
import es.spectral.menu.localserver.LocalServerSession;

/**
 * Adds a compact local-server host engine selector ({@code Vanilla} /
 * {@code BeichenMC} / {@code Calcite}) to the top-right header of the
 * Singleplayer {@link SelectWorldScreen}.
 */
@Mixin(SelectWorldScreen.class)
public abstract class SelectWorldScreenMixin extends Screen {

    @Unique
    private Button espectral$engineButton;
    @Unique
    private int espectral$lastBridgeSerial = -1;
    @Unique
    private String espectral$selectedWorldId;

    private SelectWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void espectral$addEngineToggle(CallbackInfo ci) {
        LocalServerSession.resetScreenOverride();
        if (!LocalServerBridge.configured()) {
            return;
        }
        String mcVersion = SharedConstants.getCurrentVersion().id();
        LocalServerBridge.requestStatus(mcVersion, true);
        this.espectral$engineButton = Button.builder(Component.empty(), b -> {
                    LocalServerSession.cycleEngine();
                    espectral$refreshEngineButton();
                })
                .bounds(Math.max(8, this.width - 178), 6, 170, 20)
                .build();
        this.addRenderableWidget(this.espectral$engineButton);
        this.espectral$lastBridgeSerial = LocalServerBridge.serial();
        espectral$refreshEngineButton();
    }

    @Inject(method = "repositionElements()V", at = @At("TAIL"))
    private void espectral$repositionEngineToggle(CallbackInfo ci) {
        if (this.espectral$engineButton != null) {
            this.espectral$engineButton.setPosition(Math.max(8, this.width - 178), 6);
        }
    }

    @Inject(method = "updateButtonStatus(Lnet/minecraft/world/level/storage/LevelSummary;)V", at = @At("TAIL"))
    private void espectral$onWorldSelected(LevelSummary summary, CallbackInfo ci) {
        this.espectral$selectedWorldId = summary != null ? summary.getLevelId() : null;
        if (summary != null) {
            LocalServerBridge.Status status = LocalServerBridge.status();
            if (status != null && status.worldEngines() != null) {
                String remembered = status.worldEngines().get(summary.getLevelId());
                if (remembered != null && !remembered.isEmpty()) {
                    LocalServerSession.applyInitialDefault(remembered);
                }
            }
        }
        espectral$refreshEngineButton();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.espectral$engineButton != null) {
            int cur = LocalServerBridge.serial();
            if (cur != this.espectral$lastBridgeSerial) {
                this.espectral$lastBridgeSerial = cur;
                if (this.espectral$selectedWorldId != null) {
                    LocalServerBridge.Status st = LocalServerBridge.status();
                    if (st != null && st.worldEngines() != null) {
                        String rem = st.worldEngines().get(this.espectral$selectedWorldId);
                        if (rem != null && !rem.isEmpty()) {
                            LocalServerSession.applyInitialDefault(rem);
                        }
                    }
                }
                espectral$refreshEngineButton();
            }
        }
    }

    @Unique
    private void espectral$refreshEngineButton() {
        if (this.espectral$engineButton == null) {
            return;
        }
        String engine = LocalServerSession.selectedEngine();
        LocalServerBridge.Status st = LocalServerBridge.status();

        if (!LocalServerBridge.reachable() && st == null) {
            this.espectral$engineButton.setMessage(Component.translatable("espectral.localserver.host.vanilla"));
            this.espectral$engineButton.setTooltip(Tooltip.create(
                    Component.translatable("espectral.localserver.tooltip.offline")));
            return;
        }

        if (LocalServerSession.ENGINE_VANILLA.equals(engine)) {
            this.espectral$engineButton.setMessage(Component.translatable("espectral.localserver.host.vanilla"));
            this.espectral$engineButton.setTooltip(Tooltip.create(
                    Component.translatable("espectral.localserver.tooltip.vanilla")));
            return;
        }

        LocalServerBridge.BackendInfo info = st != null ? st.findBackend(engine) : null;
        String displayName = info != null && info.name() != null
                ? info.name()
                : (LocalServerSession.ENGINE_BEICHENMC.equals(engine) ? "BeichenMC" : "Calcite");

        if (info == null) {
            this.espectral$engineButton.setMessage(
                    Component.translatable("espectral.localserver.host.engine", displayName));
            this.espectral$engineButton.setTooltip(Tooltip.create(
                    Component.translatable("espectral.localserver.tooltip.loading")));
            return;
        }

        if (!info.compatible()) {
            this.espectral$engineButton.setMessage(
                    Component.translatable("espectral.localserver.host.incompatible", displayName));
            String why = info.reason() != null
                    ? info.reason()
                    : Component.translatable("espectral.localserver.err.incompatible", displayName,
                            SharedConstants.getCurrentVersion().id()).getString();
            this.espectral$engineButton.setTooltip(Tooltip.create(Component.literal(why)));
            return;
        }

        String label = info.updateAvailable() ? displayName + " ↑" : displayName;
        this.espectral$engineButton.setMessage(Component.translatable("espectral.localserver.host.engine", label));

        StringBuilder tip = new StringBuilder();
        tip.append(displayName).append(" (").append(info.license()).append(")");
        if (info.usingCustomBinary()) {
            tip.append("\n").append(Component.translatable("espectral.localserver.tooltip.custom").getString());
        } else if (info.installedVersion() != null) {
            tip.append(" · ").append(info.installedVersion());
        } else if (info.latestVersion() != null) {
            tip.append(" · ").append(Component.translatable("espectral.localserver.tooltip.willDownload",
                    info.latestVersion()).getString());
        }
        if (info.updateAvailable() && info.latestVersion() != null) {
            tip.append("\n").append(Component.translatable("espectral.localserver.tooltip.update",
                    info.latestVersion()).getString());
        }
        tip.append("\n").append(Component.translatable("espectral.localserver.tooltip.clickCycle").getString());
        this.espectral$engineButton.setTooltip(Tooltip.create(Component.literal(tip.toString())));
    }
}
