package es.spectral.menu.localserver;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.Compat;

/**
 * One-time Minecraft EULA confirmation screen shown before the launcher
 * downloads or extracts Mojang's official server JAR for BeichenMC or Calcite.
 */
public final class LocalServerEulaScreen extends Screen {

    private static final String MOJANG_EULA_URL = "https://aka.ms/MinecraftEULA";

    private final Screen parent;
    private final String backendId;
    private final String backendName;
    private final String worldId;
    private final String worldName;
    private final String mcVersion;
    private final int renderDistance;
    private final int simulationDistance;
    private final Runnable fallbackVanilla;
    private final Runnable onAcceptOverride;

    public LocalServerEulaScreen(
            Screen parent,
            String backendId,
            String backendName,
            String worldId,
            String worldName,
            String mcVersion,
            int renderDistance,
            int simulationDistance,
            Runnable fallbackVanilla) {
        this(parent, backendId, backendName, worldId, worldName, mcVersion,
                renderDistance, simulationDistance, fallbackVanilla, null);
    }

    public LocalServerEulaScreen(
            Screen parent,
            String backendId,
            String backendName,
            String worldId,
            String worldName,
            String mcVersion,
            int renderDistance,
            int simulationDistance,
            Runnable fallbackVanilla,
            Runnable onAcceptOverride) {
        super(Component.translatable("espectral.localserver.eula.title"));
        this.parent = parent;
        this.backendId = backendId;
        this.backendName = backendName;
        this.worldId = worldId;
        this.worldName = worldName;
        this.mcVersion = mcVersion;
        this.renderDistance = renderDistance;
        this.simulationDistance = simulationDistance;
        this.fallbackVanilla = fallbackVanilla;
        this.onAcceptOverride = onAcceptOverride;
    }

    @Override
    protected void init() {
        super.init();
        this.clearWidgets();
        int cx = this.width / 2;
        int cy = this.height / 2;
        int boxW = Math.min(this.width - 40, 340);

        StringWidget header = new StringWidget(
                cx - boxW / 2, cy - 66, boxW, 14,
                this.title, this.font);
        this.addRenderableWidget(header);

        MultiLineTextWidget body = new MultiLineTextWidget(
                cx - boxW / 2, cy - 42,
                Component.translatable("espectral.localserver.eula.body", backendName, MOJANG_EULA_URL),
                this.font);
        body.setMaxWidth(boxW);
        body.setCentered(true);
        this.addRenderableWidget(body);

        int btnY = cy + 28;
        this.addRenderableWidget(Button.builder(
                        Component.translatable("espectral.localserver.eula.read"),
                        b -> Compat.openUri(MOJANG_EULA_URL))
                .bounds(cx - 105, btnY, 210, 20)
                .build());

        this.addRenderableWidget(Button.builder(
                        Component.translatable("espectral.localserver.eula.accept"),
                        b -> {
                            if (onAcceptOverride != null) {
                                onAcceptOverride.run();
                                return;
                            }
                            Minecraft mc = Minecraft.getInstance();
                            if (mc != null) {
                                Compat.open(mc, new LocalServerConnectingScreen(
                                        parent, backendId, backendName, worldId, worldName,
                                        mcVersion, renderDistance, simulationDistance,
                                        true, null, fallbackVanilla));
                            }
                        })
                .bounds(cx - 154, btnY + 28, 150, 20)
                .build());

        this.addRenderableWidget(Button.builder(
                        Component.translatable("espectral.common.cancel"),
                        b -> onClose())
                .bounds(cx + 4, btnY + 28, 150, 20)
                .build());
    }

    @Override
    public void onClose() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            Compat.open(mc, parent);
        }
    }
}
