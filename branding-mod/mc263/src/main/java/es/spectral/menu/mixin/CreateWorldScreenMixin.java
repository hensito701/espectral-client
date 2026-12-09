package es.spectral.menu.mixin;

import java.nio.file.Path;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.gamerules.GameRuleMap;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.SavedDataStorage;

import es.spectral.menu.Compat;
import es.spectral.menu.localserver.LocalServerBridge;
import es.spectral.menu.localserver.LocalServerConnectingScreen;
import es.spectral.menu.localserver.LocalServerEngineBar;
import es.spectral.menu.localserver.LocalServerEulaScreen;
import es.spectral.menu.localserver.LocalServerSession;

/**
 * Adds the brand-styled 3-pill local-server toggle ({@code Vanilla} ·
 * {@code BeichenMC} · {@code Calcite}) right above the footer buttons of
 * {@link CreateWorldScreen} — visible across Game/World/More tabs and
 * immediately accessible even when 0 worlds exist — and persists the freshly
 * configured world ({@code level.dat}, {@code world_gen_settings.dat},
 * {@code game_rules.dat}, and copied {@code datapacks/}) before handing off
 * directly to BeichenMC or Calcite without spinning up Mojang's IntegratedServer.
 */
@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin extends Screen {

    @Unique
    private static final Logger ESPECTRAL_LOG = LoggerFactory.getLogger("espectral-client");
    @Unique
    private static final int ESPECTRAL_FOOTER_HEIGHT = 60;

    @Shadow
    @Final
    private HeaderAndFooterLayout layout;

    @Shadow
    @Final
    private WorldCreationUiState uiState;

    @Shadow
    private Path tempDataPackDir;

    @Invoker("createNewWorldDirectory")
    private static Optional<LevelStorageSource.LevelStorageAccess> espectral$invokeCreateNewWorldDirectory(
            Minecraft minecraft, String folderName, Path tempDataPackDir) {
        throw new AssertionError();
    }

    @Invoker("removeTempDataPackDir")
    protected abstract void espectral$invokeRemoveTempDataPackDir();

    @Invoker("createNewWorld")
    protected abstract boolean espectral$invokeCreateNewWorld(
            LayeredRegistryAccess<RegistryLayer> registries,
            LevelDataAndDimensions.WorldDataAndGenSettings worldDataAndGenSettings,
            Optional<GameRules> gameRules);

    @Unique
    private LocalServerEngineBar espectral$engineBar;
    @Unique
    private int espectral$lastBridgeSerial = -1;

    private CreateWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("HEAD"))
    private void espectral$expandFooterForBar(CallbackInfo ci) {
        if (LocalServerBridge.configured()) {
            this.layout.setFooterHeight(ESPECTRAL_FOOTER_HEIGHT);
        }
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void espectral$addEngineBar(CallbackInfo ci) {
        if (!LocalServerBridge.configured()) {
            return;
        }
        String mcVersion = SharedConstants.getCurrentVersion().id();
        LocalServerBridge.requestStatus(mcVersion, true);
        this.espectral$engineBar = new LocalServerEngineBar(null);
        this.espectral$engineBar.attach(this::addRenderableWidget);
        this.espectral$lastBridgeSerial = LocalServerBridge.serial();
        this.espectral$repositionFooterAndBar();
        this.espectral$engineBar.refresh();
    }

    @Inject(method = "repositionElements()V", at = @At("TAIL"))
    private void espectral$repositionEngineBar(CallbackInfo ci) {
        this.espectral$repositionFooterAndBar();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.espectral$engineBar != null) {
            int cur = LocalServerBridge.serial();
            if (cur != this.espectral$lastBridgeSerial) {
                this.espectral$lastBridgeSerial = cur;
                this.espectral$engineBar.refresh();
            }
        }
    }

    @Unique
    private void espectral$repositionFooterAndBar() {
        if (this.espectral$engineBar == null) {
            return;
        }
        // Place vanilla's Create / Cancel buttons cleanly at the bottom row (height - 26),
        // and our 308px 3-pill toggle centered directly above them (height - 52).
        int bottomBtnY = this.height - 26;
        this.layout.visitWidgets(w -> {
            if (!this.espectral$engineBar.contains(w)) {
                w.setY(bottomBtnY);
            }
        });
        this.espectral$engineBar.positionCentered(this.width, this.height - 52);
    }

    @Inject(
            method = "createNewWorld(Lnet/minecraft/core/LayeredRegistryAccess;Lnet/minecraft/world/level/storage/LevelDataAndDimensions$WorldDataAndGenSettings;Ljava/util/Optional;)Z",
            at = @At("HEAD"),
            cancellable = true)
    private void espectral$maybeCreateOnLocalServer(
            LayeredRegistryAccess<RegistryLayer> registries,
            LevelDataAndDimensions.WorldDataAndGenSettings worldDataAndGenSettings,
            Optional<GameRules> gameRulesOpt,
            CallbackInfoReturnable<Boolean> cir) {
        String engine = LocalServerSession.selectedEngine();
        if (LocalServerSession.ENGINE_VANILLA.equals(engine) || !LocalServerBridge.configured()) {
            return;
        }
        cir.setReturnValue(true);

        Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
        String mcVersion = SharedConstants.getCurrentVersion().id();
        String displayName = LocalServerSession.ENGINE_BEICHENMC.equals(engine) ? "BeichenMC" : "Calcite";
        String requestedName = this.uiState.getName().trim();
        String targetFolder = this.uiState.getTargetFolder();
        String labelName = requestedName.isEmpty() ? targetFolder : requestedName;
        int renderDist = mc.options.renderDistance().get();
        int simDist = mc.options.simulationDistance().get();

        Runnable preSaveFallbackVanilla = () -> {
            LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_VANILLA, true);
            this.espectral$invokeCreateNewWorld(registries, worldDataAndGenSettings, gameRulesOpt);
        };

        LocalServerBridge.Status status = LocalServerBridge.status();
        if (!LocalServerBridge.reachable() || status == null) {
            Compat.open(mc, new LocalServerConnectingScreen(
                    this, engine, displayName, targetFolder, labelName,
                    mcVersion, renderDist, simDist, false,
                    Component.translatable("espectral.localserver.tooltip.offline").getString(),
                    preSaveFallbackVanilla));
            return;
        }

        LocalServerBridge.BackendInfo info = status.findBackend(engine);
        if (info != null && info.name() != null && !info.name().isEmpty()) {
            displayName = info.name();
        }
        if (info != null && !info.compatible()) {
            String why = info.reason() != null
                    ? info.reason()
                    : Component.translatable("espectral.localserver.err.incompatible", displayName, mcVersion)
                            .getString();
            Compat.open(mc, new LocalServerConnectingScreen(
                    this, engine, displayName, targetFolder, labelName,
                    mcVersion, renderDist, simDist, false, why, preSaveFallbackVanilla));
            return;
        }

        final String finalDisplayName = displayName;
        Runnable persistAndLaunch = () -> espectral$persistWorldAndConnect(
                mc, engine, finalDisplayName, labelName, mcVersion, renderDist, simDist,
                !status.eulaAccepted(), registries, worldDataAndGenSettings, gameRulesOpt);

        if (!status.eulaAccepted()) {
            Compat.open(mc, new LocalServerEulaScreen(
                    this, engine, finalDisplayName, targetFolder, labelName,
                    mcVersion, renderDist, simDist, preSaveFallbackVanilla, persistAndLaunch));
            return;
        }

        persistAndLaunch.run();
    }

    @Unique
    private void espectral$persistWorldAndConnect(
            Minecraft mc,
            String engine,
            String displayName,
            String worldName,
            String mcVersion,
            int renderDist,
            int simDist,
            boolean acceptEula,
            LayeredRegistryAccess<RegistryLayer> registries,
            LevelDataAndDimensions.WorldDataAndGenSettings worldDataAndGenSettings,
            Optional<GameRules> gameRulesOpt) {
        String targetFolder = this.uiState.getTargetFolder();
        Optional<LevelStorageSource.LevelStorageAccess> optAccess =
                espectral$invokeCreateNewWorldDirectory(mc, targetFolder, this.tempDataPackDir);
        if (optAccess.isEmpty()) {
            SystemToast.onPackCopyFailure(mc, targetFolder);
            Compat.open(mc, this);
            return;
        }

        String actualWorldId;
        try (LevelStorageSource.LevelStorageAccess access = optAccess.get()) {
            actualWorldId = access.getLevelId();
            access.saveDataTag(worldDataAndGenSettings.data());
            try (SavedDataStorage sds = new SavedDataStorage(
                    access.getLevelPath(LevelResource.DATA),
                    mc.getFixerUpper(),
                    registries.compositeAccess())) {
                sds.set(WorldGenSettings.TYPE, worldDataAndGenSettings.genSettings());
                if (gameRulesOpt.isPresent()) {
                    GameRuleMap ruleMap = sds.computeIfAbsent(GameRuleMap.TYPE);
                    GameRules rules = new GameRules(worldDataAndGenSettings.data().enabledFeatures(), ruleMap);
                    rules.setAll(gameRulesOpt.get(), null);
                    ruleMap.setDirty();
                }
                sds.saveAndJoin();
            }
        } catch (Exception e) {
            ESPECTRAL_LOG.error("Failed to save new world '{}' for local server {}", targetFolder, engine, e);
            Compat.open(mc, new LocalServerConnectingScreen(
                    this, engine, displayName, targetFolder, worldName,
                    mcVersion, renderDist, simDist, acceptEula,
                    "Failed to save world data: " + e.getMessage(),
                    () -> {
                        LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_VANILLA, true);
                        this.espectral$invokeCreateNewWorld(registries, worldDataAndGenSettings, gameRulesOpt);
                    }));
            return;
        }

        this.espectral$invokeRemoveTempDataPackDir();

        // After saving the world to disk, returning from Back opens SelectWorldScreen (so the new
        // world is right there) and Play Vanilla Instead opens the exact saved world directly.
        Screen postReturn = new SelectWorldScreen(new TitleScreen());
        Runnable postFallbackVanilla = () -> {
            LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_VANILLA, true);
            mc.createWorldOpenFlows().openWorld(actualWorldId, () -> Compat.open(mc, new SelectWorldScreen(new TitleScreen())));
        };

        Compat.open(mc, new LocalServerConnectingScreen(
                postReturn, engine, displayName, actualWorldId, worldName,
                mcVersion, renderDist, simDist, acceptEula, null, postFallbackVanilla));
    }
}
