package es.spectral.menu.localserver;

import java.util.function.Consumer;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Reusable 3-pill segmented toggle ({@code Vanilla} · {@code BeichenMC} ·
 * {@code Calcite}) rendered with brand colors via {@link LocalServerButtonStyle}.
 * Shared by {@code SelectWorldScreenMixin} and {@code CreateWorldScreenMixin}.
 */
public final class LocalServerEngineBar {

    public static final int TOTAL_WIDTH = 308;
    public static final int HEIGHT = 20;
    private static final int GAP = 4;

    private final Button vanillaBtn;
    private final Button beichenBtn;
    private final Button calciteBtn;

    public LocalServerEngineBar(Runnable onChanged) {
        this.vanillaBtn = Button.builder(Component.empty(), b -> {
                    LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_VANILLA, true);
                    refresh();
                    if (onChanged != null) onChanged.run();
                })
                .bounds(0, 0, 96, HEIGHT)
                .build();

        this.beichenBtn = Button.builder(Component.empty(), b -> {
                    LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_BEICHENMC, true);
                    refresh();
                    if (onChanged != null) onChanged.run();
                })
                .bounds(0, 0, 108, HEIGHT)
                .build();

        this.calciteBtn = Button.builder(Component.empty(), b -> {
                    LocalServerSession.setSelectedEngine(LocalServerSession.ENGINE_CALCITE, true);
                    refresh();
                    if (onChanged != null) onChanged.run();
                })
                .bounds(0, 0, 96, HEIGHT)
                .build();

        refresh();
    }

    public void attach(Consumer<Button> addWidget) {
        addWidget.accept(vanillaBtn);
        addWidget.accept(beichenBtn);
        addWidget.accept(calciteBtn);
    }

    public boolean contains(Object widget) {
        return widget == vanillaBtn || widget == beichenBtn || widget == calciteBtn;
    }

    /**
     * Positions all three pills horizontally centered at {@code y}, matching the
     * standard 308px Minecraft footer width (and shrinking gracefully on narrow screens).
     */
    public void positionCentered(int screenWidth, int y) {
        int totalW = Math.min(TOTAL_WIDTH, Math.max(220, screenWidth - 16));
        int avail = totalW - GAP * 2;
        int midW = Math.round(avail * 0.36f);
        int sideW = (avail - midW) / 2;
        int rightW = avail - midW - sideW;
        int startX = (screenWidth - totalW) / 2;

        vanillaBtn.setPosition(startX, y);
        vanillaBtn.setWidth(sideW);

        beichenBtn.setPosition(startX + sideW + GAP, y);
        beichenBtn.setWidth(midW);

        calciteBtn.setPosition(startX + sideW + GAP + midW + GAP, y);
        calciteBtn.setWidth(rightW);
    }

    public void refresh() {
        String selected = LocalServerSession.selectedEngine();
        LocalServerBridge.Status st = LocalServerBridge.status();
        boolean online = LocalServerBridge.reachable() || st != null;

        // 1. Vanilla pill (always available)
        boolean selVanilla = LocalServerSession.ENGINE_VANILLA.equals(selected);
        LocalServerButtonStyle.register(vanillaBtn, LocalServerSession.ENGINE_VANILLA, selVanilla, true);
        vanillaBtn.setMessage(styledText("Vanilla", selVanilla, true, 0xFFFDE68A, 0xFFCBD5E1, 0xFF8B95A8));
        vanillaBtn.setTooltip(Tooltip.create(Component.translatable("espectral.localserver.tooltip.vanillaBtn")));

        // 2. BeichenMC pill (crimson red)
        updateBackendButton(
                beichenBtn,
                LocalServerSession.ENGINE_BEICHENMC,
                "BeichenMC",
                LocalServerSession.ENGINE_BEICHENMC.equals(selected),
                online,
                st != null ? st.findBackend(LocalServerSession.ENGINE_BEICHENMC) : null,
                0xFFFFFFFF,
                0xFFFCA5A5,
                0xFF8C727A);

        // 3. Calcite pill (emerald green)
        updateBackendButton(
                calciteBtn,
                LocalServerSession.ENGINE_CALCITE,
                "Calcite",
                LocalServerSession.ENGINE_CALCITE.equals(selected),
                online,
                st != null ? st.findBackend(LocalServerSession.ENGINE_CALCITE) : null,
                0xFFFFFFFF,
                0xFF86EFAC,
                0xFF728C77);
    }

    private static void updateBackendButton(
            Button btn,
            String engineId,
            String defaultName,
            boolean selected,
            boolean online,
            LocalServerBridge.BackendInfo info,
            int selRgb,
            int idleRgb,
            int dimRgb) {
        boolean compatible = online && (info == null || info.compatible());
        String name = (info != null && info.name() != null && !info.name().isEmpty()) ? info.name() : defaultName;
        String text = (info != null && !info.compatible()) ? name + " (N/A)" : name;

        LocalServerButtonStyle.register(btn, engineId, selected, compatible);
        btn.setMessage(styledText(text, selected, compatible, selRgb, idleRgb, dimRgb));

        if (!online) {
            btn.setTooltip(Tooltip.create(Component.translatable("espectral.localserver.tooltip.offline")));
            return;
        }
        if (info == null) {
            btn.setTooltip(Tooltip.create(Component.translatable("espectral.localserver.tooltip.loading")));
            return;
        }

        StringBuilder tip = new StringBuilder();
        tip.append(name).append(" (").append(info.license()).append(")");
        if (info.usingCustomBinary()) {
            tip.append("\n").append(Component.translatable("espectral.localserver.tooltip.custom").getString());
        } else if (info.installedVersion() != null) {
            tip.append(" · ").append(info.installedVersion());
        } else if (info.latestVersion() != null) {
            tip.append("\n").append(
                    Component.translatable("espectral.localserver.tooltip.willDownload", info.latestVersion())
                            .getString());
        }
        if (!info.compatible() && info.reason() != null) {
            tip.append("\n").append(info.reason());
        } else if (info.updateAvailable() && info.latestVersion() != null) {
            tip.append("\n").append(
                    Component.translatable("espectral.localserver.tooltip.update", info.latestVersion())
                            .getString());
        } else if (info.compatible()) {
            tip.append("\n").append(Component.translatable("espectral.localserver.tooltip.rustBenefit").getString());
        }
        btn.setTooltip(Tooltip.create(Component.literal(tip.toString())));
    }

    private static MutableComponent styledText(
            String text, boolean selected, boolean available,
            int selRgb, int idleRgb, int dimRgb) {
        int rgb = !available ? dimRgb : (selected ? selRgb : idleRgb);
        return Component.literal(text).withStyle(s -> s.withColor(rgb).withBold(selected));
    }
}
