package es.spectral.menu.localserver;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;

/**
 * Progress, mod-compatibility warning, and error handoff screen while
 * Espectral Client prepares and boots a local BeichenMC or Calcite server
 * before handing off to vanilla's {@link ConnectScreen}.
 */
public final class LocalServerConnectingScreen extends Screen {

    private final Screen parent;
    private final String backendId;
    private final String backendName;
    private final String worldId;
    private final String worldName;
    private final String mcVersion;
    private final int renderDistance;
    private final int simulationDistance;
    private final boolean acceptEula;
    private final Runnable fallbackVanilla;

    private volatile String jobId;
    private volatile String statusMessage;
    private volatile String errorMessage;
    private volatile List<String> modsWarning = List.of();
    private volatile boolean pollInFlight;
    private volatile boolean finished;
    private volatile boolean cancelled;
    private int tickCounter;

    private MultiLineTextWidget statusWidget;
    private MultiLineTextWidget warningWidget;
    private Button primaryActionBtn;
    private Button secondaryActionBtn;

    public LocalServerConnectingScreen(
            Screen parent,
            String backendId,
            String backendName,
            String worldId,
            String worldName,
            String mcVersion,
            int renderDistance,
            int simulationDistance,
            boolean acceptEula,
            String immediateError,
            Runnable fallbackVanilla) {
        super(Component.translatable("espectral.localserver.connecting.title", worldName, backendName));
        this.parent = parent;
        this.backendId = backendId;
        this.backendName = backendName;
        this.worldId = worldId;
        this.worldName = worldName;
        this.mcVersion = mcVersion;
        this.renderDistance = renderDistance;
        this.simulationDistance = simulationDistance;
        this.acceptEula = acceptEula;
        this.fallbackVanilla = fallbackVanilla;
        this.errorMessage = immediateError;
        this.statusMessage = immediateError != null
                ? immediateError
                : Component.translatable("espectral.localserver.connecting.starting", backendName).getString();
    }

    @Override
    protected void init() {
        super.init();
        this.clearWidgets();
        int cx = this.width / 2;
        int cy = this.height / 2;
        int boxW = Math.min(this.width - 40, 360);

        this.addRenderableWidget(new StringWidget(cx - boxW / 2, cy - 68, boxW, 14, this.title, this.font));

        this.statusWidget = new MultiLineTextWidget(
                cx - boxW / 2, cy - 42,
                Component.literal(this.statusMessage != null ? this.statusMessage : ""),
                this.font);
        this.statusWidget.setMaxWidth(boxW);
        this.statusWidget.setCentered(true);
        this.addRenderableWidget(this.statusWidget);

        if (!this.modsWarning.isEmpty()) {
            String list = String.join(", ", this.modsWarning);
            this.warningWidget = new MultiLineTextWidget(
                    cx - boxW / 2, cy + 4,
                    Component.translatable("espectral.localserver.modsWarning", list),
                    this.font);
            this.warningWidget.setMaxWidth(boxW);
            this.warningWidget.setCentered(true);
            this.addRenderableWidget(this.warningWidget);
        }

        if (this.errorMessage != null) {
            if (this.fallbackVanilla != null) {
                this.primaryActionBtn = Button.builder(
                                Component.translatable("espectral.localserver.fallbackVanilla"),
                                b -> {
                                    LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_VANILLA, true);
                                    this.fallbackVanilla.run();
                                })
                        .bounds(cx - 154, cy + 50, 150, 20)
                        .build();
                this.secondaryActionBtn = Button.builder(
                                Component.translatable("espectral.suite.back"),
                                b -> onClose())
                        .bounds(cx + 4, cy + 50, 150, 20)
                        .build();
                this.addRenderableWidget(this.primaryActionBtn);
                this.addRenderableWidget(this.secondaryActionBtn);
            } else {
                this.secondaryActionBtn = Button.builder(
                                Component.translatable("espectral.suite.back"),
                                b -> onClose())
                        .bounds(cx - 100, cy + 50, 200, 20)
                        .build();
                this.addRenderableWidget(this.secondaryActionBtn);
            }
        } else {
            this.secondaryActionBtn = Button.builder(
                            Component.translatable("espectral.common.cancel"),
                            b -> cancelAndClose())
                    .bounds(cx - 100, cy + 50, 200, 20)
                    .build();
            this.addRenderableWidget(this.secondaryActionBtn);
            if (this.jobId == null && !this.finished) {
                beginStart();
            }
        }
    }

    private void beginStart() {
        Minecraft mc = Minecraft.getInstance();
        String playerName = mc != null && mc.getUser() != null ? mc.getUser().getName() : "Player";
        String playerUuid = mc != null && mc.getUser() != null && mc.getUser().getProfileId() != null
                ? mc.getUser().getProfileId().toString()
                : "";
        boolean onlineMode = mc != null && mc.getUser() != null
                && mc.getUser().getAccessToken() != null
                && !mc.getUser().getAccessToken().isEmpty()
                && !"0".equals(mc.getUser().getAccessToken());

        LocalServerBridge.startAsync(
                backendId,
                worldId,
                mcVersion,
                playerName,
                playerUuid,
                onlineMode,
                renderDistance,
                simulationDistance,
                acceptEula,
                result -> {
                    if (cancelled) return;
                    Minecraft client = Minecraft.getInstance();
                    if (client == null) return;
                    client.execute(() -> {
                        if (cancelled) return;
                        if (!result.ok()) {
                            fail(result.errorMessage() != null
                                    ? result.errorMessage()
                                    : "Could not start local server.");
                            return;
                        }
                        this.jobId = result.jobId();
                    });
                });
    }

    @Override
    public void tick() {
        super.tick();
        if (finished || cancelled || errorMessage != null || jobId == null || pollInFlight) {
            return;
        }
        if ((tickCounter++ % 5) != 0) {
            return;
        }
        pollInFlight = true;
        final String currentJob = jobId;
        LocalServerBridge.pollAsync(currentJob, view -> {
            pollInFlight = false;
            if (cancelled) return;
            Minecraft client = Minecraft.getInstance();
            if (client == null) return;
            client.execute(() -> applyPoll(view));
        });
    }

    private void applyPoll(LocalServerBridge.JobView view) {
        if (cancelled || finished || view == null) return;
        boolean rebuild = false;
        if (view.serverModsWarning() != null && !view.serverModsWarning().equals(this.modsWarning)) {
            this.modsWarning = view.serverModsWarning();
            rebuild = true;
        }
        String msg = view.message();
        if (view.progressPct() != null && !"ready".equals(view.state()) && !"failed".equals(view.state())) {
            msg = msg + " (" + view.progressPct() + "%)";
        }
        this.statusMessage = msg;

        if ("failed".equals(view.state()) || "cancelled".equals(view.state())) {
            fail(view.error() != null && !view.error().isEmpty() ? view.error() : msg);
            return;
        }
        if ("ready".equals(view.state()) && view.port() != null && view.port() > 0) {
            finished = true;
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                int port = view.port();
                LocalServerSession.markConnected(
                        backendId,
                        view.version() != null ? view.version() : "",
                        worldId,
                        worldName,
                        port);
                String address = "127.0.0.1:" + port;
                ServerData data = new ServerData(
                        worldName + " (" + backendName + ")",
                        address,
                        ServerData.Type.OTHER);
                ConnectScreen.startConnecting(
                        parent,
                        mc,
                        ServerAddress.parseString(address),
                        data,
                        false,
                        null);
            }
            return;
        }
        if (rebuild) {
            this.init();
        } else if (this.statusWidget != null) {
            this.statusWidget.setMessage(Component.literal(this.statusMessage));
        }
    }

    private void fail(String message) {
        this.finished = true;
        this.errorMessage = message;
        this.statusMessage = message;
        this.init();
    }

    private void cancelAndClose() {
        this.cancelled = true;
        this.finished = true;
        if (this.jobId != null) {
            LocalServerBridge.cancelAsync(this.jobId);
        }
        onClose();
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public void onClose() {
        if (!this.finished && !this.cancelled && this.jobId != null) {
            this.cancelled = true;
            LocalServerBridge.cancelAsync(this.jobId);
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            Compat.open(mc, parent);
        }
    }
}
