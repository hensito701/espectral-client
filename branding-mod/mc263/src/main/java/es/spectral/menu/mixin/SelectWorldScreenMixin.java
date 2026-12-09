package es.spectral.menu.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.SharedConstants;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelSummary;

import es.spectral.menu.localserver.LocalServerBridge;
import es.spectral.menu.localserver.LocalServerEngineBar;
import es.spectral.menu.localserver.LocalServerSession;

/**
 * Adds the brand-styled 3-pill local-server toggle ({@code Vanilla} ·
 * {@code BeichenMC} · {@code Calcite}) cleanly below the search bar in the
 * Singleplayer {@link SelectWorldScreen} header.
 */
@Mixin(SelectWorldScreen.class)
public abstract class SelectWorldScreenMixin extends Screen {

    @Unique
    private static final int ESPECTRAL_HEADER_HEIGHT = 76;

    @Shadow
    @Final
    private HeaderAndFooterLayout layout;

    @Shadow
    protected EditBox searchBox;

    @Unique
    private LocalServerEngineBar espectral$engineBar;
    @Unique
    private int espectral$lastBridgeSerial = -1;
    @Unique
    private String espectral$selectedWorldId;

    private SelectWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("HEAD"))
    private void espectral$expandHeaderForBar(CallbackInfo ci) {
        if (LocalServerBridge.configured()) {
            this.layout.setHeaderHeight(ESPECTRAL_HEADER_HEIGHT);
        }
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void espectral$addEngineBar(CallbackInfo ci) {
        LocalServerSession.resetScreenOverride();
        if (!LocalServerBridge.configured()) {
            return;
        }
        String mcVersion = SharedConstants.getCurrentVersion().id();
        LocalServerBridge.requestStatus(mcVersion, true);
        this.espectral$engineBar = new LocalServerEngineBar(null);
        this.espectral$engineBar.attach(this::addRenderableWidget);
        this.espectral$lastBridgeSerial = LocalServerBridge.serial();
        this.espectral$repositionHeaderAndBar();
        this.espectral$engineBar.refresh();
    }

    @Inject(method = "repositionElements()V", at = @At("TAIL"))
    private void espectral$repositionEngineBar(CallbackInfo ci) {
        this.espectral$repositionHeaderAndBar();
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
        if (this.espectral$engineBar != null) {
            this.espectral$engineBar.refresh();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (this.espectral$engineBar != null) {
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
                this.espectral$engineBar.refresh();
            }
        }
    }

    @Unique
    private void espectral$repositionHeaderAndBar() {
        if (this.espectral$engineBar == null) {
            return;
        }
        // Keep the title + search box at their crisp original top position (y=20 for searchBox)
        // so the 3-pill toggle sits right underneath with clean breathing room above the world list.
        if (this.searchBox != null) {
            int delta = this.searchBox.getY() - 20;
            if (delta > 0) {
                this.layout.visitWidgets(w -> {
                    if (!this.espectral$engineBar.contains(w) && w.getY() < ESPECTRAL_HEADER_HEIGHT) {
                        w.setY(Math.max(4, w.getY() - delta));
                    }
                });
            }
        }
        int barY = this.searchBox != null
                ? this.searchBox.getY() + this.searchBox.getHeight() + 6
                : 46;
        this.espectral$engineBar.positionCentered(this.width, barY);
    }
}
