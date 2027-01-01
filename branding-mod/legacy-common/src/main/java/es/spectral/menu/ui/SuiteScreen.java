package es.spectral.menu.ui;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.FeatureRegistry;

/**
 * The Suite control panel: master chip, live search, category filter,
 * paginated feature rows, gear settings buttons, and footer actions.
 */
public class SuiteScreen extends BaseSuiteScreen implements SuiteSheet {

    public static final String QA_SCREEN_PROPERTY = "espectral.suite.screen";
    public static final String QA_SEARCH_PROPERTY = "espectral.suite.search";
    public static final String SUPPORT_URL = "https://espectral.uhce.top/donaciones";

    private static final Logger LOGGER = LogManager.getLogger("espectral-menu");
    private static final String CATEGORY_ALL = "all";
    private static final int GLASS_W = 104;
    private static boolean qaSearchLogged;

    private final Screen parent;
    private String search = "";
    private String category = CATEGORY_ALL;
    private int page;

    private int pageSize = 5;
    private int lastPages = 1;
    private final List<FeatureRegistry.Feature> slotFeatures = new ArrayList<>();
    private TextLabel headerLabel;
    private Button glassChip;
    private Button masterChip;
    private final List<TextLabel> rowLabels = new ArrayList<>();
    private final List<Button> rowToggles = new ArrayList<>();
    private final List<Button> rowConfigs = new ArrayList<>();
    private final List<Button> categoryButtons = new ArrayList<>();
    private final List<String> categoryButtonIds = new ArrayList<>();
    private TextLabel emptyLabel;
    private Button pagerPrev;
    private Button pagerNext;
    private TextLabel pagerLabel;

    public SuiteScreen(Screen parent) {
        super(Compat.translatable("espectral.suite.title"));
        this.parent = parent;
        String prefill = System.getProperty(QA_SEARCH_PROPERTY);
        if (prefill != null) {
            this.search = prefill;
            if (!qaSearchLogged) {
                qaSearchLogged = true;
                LOGGER.info("QA: suite search prefilled ({} chars)", prefill.length());
            }
        }
    }

    public Screen parentScreen() {
        return parent;
    }

    public List<Button> gearButtons() {
        return this.rowConfigs;
    }

    @Override
    protected void init() {
        super.init();
        ClientConfig.getInstance().load();
        this.clearSuiteWidgets();
        this.rowLabels.clear();
        this.rowToggles.clear();
        this.rowConfigs.clear();
        this.categoryButtons.clear();
        this.categoryButtonIds.clear();
        this.slotFeatures.clear();

        int innerX = SuiteTheme.panelX(this.width) + SuiteTheme.MARGIN;
        int innerW = SuiteTheme.panelWidth(this.width) - 2 * SuiteTheme.MARGIN;
        int y = SuiteTheme.PANEL_TOP + SuiteTheme.PAD;

        this.headerLabel = this.addLabel(innerX, y,
                innerW - SuiteTheme.MASTER_W - GLASS_W - 2 * SuiteTheme.GAP, SuiteTheme.HEADER_H,
                Compat.empty(), false);
        this.glassChip = this.addSuiteWidget(Compat.button(
                innerX + innerW - SuiteTheme.MASTER_W - SuiteTheme.GAP - GLASS_W, y,
                GLASS_W, SuiteTheme.HEADER_H,
                Compat.translatable("espectral.suite.glass.off"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        ClientConfig config = ClientConfig.getInstance();
                        boolean isLiquid = "liquido".equals(config.hudTheme());
                        config.setHudTheme(isLiquid ? "cristal" : "liquido");
                        SuiteScreen.this.refreshList();
                    }
                }));
        this.setTooltip(this.glassChip, Compat.translatable("espectral.suite.glass.tooltip"));
        this.masterChip = this.addSuiteWidget(Compat.button(
                innerX + innerW - SuiteTheme.MASTER_W, y,
                SuiteTheme.MASTER_W, SuiteTheme.HEADER_H,
                Compat.translatable("espectral.suite.master.on"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        ClientConfig config = ClientConfig.getInstance();
                        config.setSuiteEnabled(!config.isSuiteEnabled());
                        SuiteScreen.this.refreshList();
                    }
                }));
        y += SuiteTheme.HEADER_H + 2;

        final String hint = Compat.translatable("espectral.suite.search.hint").getString();
        final EditBox searchBox = Compat.editBox(this.font, innerX, y, innerW, SuiteTheme.SEARCH_H,
                Compat.translatable("espectral.suite.subtitle"));
        searchBox.setMaxLength(64);
        searchBox.setValue(this.search);
        searchBox.setSuggestion(this.search.isEmpty() ? hint : "");
        searchBox.setResponder(new Consumer<String>() {
            @Override
            public void accept(String value) {
                SuiteScreen.this.search = value;
                searchBox.setSuggestion(value == null || value.isEmpty() ? hint : "");
                SuiteScreen.this.page = 0;
                SuiteScreen.this.refreshList();
            }
        });
        this.addSuiteWidget(searchBox);
        y += SuiteTheme.SEARCH_H + 2;

        List<String> categories = new ArrayList<>();
        categories.add(CATEGORY_ALL);
        categories.addAll(FeatureRegistry.categoryIds());
        int catW = (innerW - SuiteTheme.GAP * (categories.size() - 1)) / categories.size();
        for (int i = 0; i < categories.size(); i++) {
            final String id = categories.get(i);
            Component caption = CATEGORY_ALL.equals(id)
                    ? Compat.translatable("espectral.suite.category.all")
                    : Compat.translatable(FeatureRegistry.categoryKey(id));
            Button cat = Compat.button(innerX + i * (catW + SuiteTheme.GAP), y, catW, SuiteTheme.CAT_H,
                    caption, new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            SuiteScreen.this.category = id;
                            SuiteScreen.this.page = 0;
                            SuiteScreen.this.refreshList();
                        }
                    });
            this.categoryButtons.add(cat);
            this.categoryButtonIds.add(id);
            this.addSuiteWidget(cat);
        }
        y += SuiteTheme.CAT_H + 3;

        int rowsTop = y;
        int footerY = SuiteTheme.footerY(this.height);
        int rowsBottom = footerY - SuiteTheme.GAP - SuiteTheme.PAGER_H - 2;
        this.pageSize = Math.max(1, (rowsBottom - rowsTop) / SuiteTheme.ROW_H);
        int labelW = innerW - SuiteTheme.TOGGLE_W - SuiteTheme.CONFIG_W - 2 * SuiteTheme.GAP;
        for (int i = 0; i < this.pageSize; i++) {
            final int slot = i;
            int rowY = rowsTop + i * SuiteTheme.ROW_H;
            TextLabel label = this.addLabel(innerX, rowY + 4, labelW, 12, Compat.empty(), false);
            this.rowLabels.add(label);

            Button gear = Compat.button(
                    innerX + innerW - SuiteTheme.TOGGLE_W - SuiteTheme.CONFIG_W - SuiteTheme.GAP,
                    rowY, SuiteTheme.CONFIG_W, SuiteTheme.FOOTER_H,
                    Compat.empty(), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            SuiteScreen.this.openConfig(slot);
                        }
                    });
            this.setTooltip(gear, Compat.translatable("espectral.suite.config"));
            this.rowConfigs.add(gear);
            this.addSuiteWidget(gear);

            Button toggle = Compat.button(
                    innerX + innerW - SuiteTheme.TOGGLE_W, rowY,
                    SuiteTheme.TOGGLE_W, SuiteTheme.FOOTER_H,
                    Compat.translatable("espectral.suite.state.off"), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            if (slot < SuiteScreen.this.slotFeatures.size()) {
                                FeatureRegistry.Feature feature = SuiteScreen.this.slotFeatures.get(slot);
                                ClientConfig config = ClientConfig.getInstance();
                                config.setFeatureEnabled(feature.id(),
                                        !config.isFeatureEnabledRaw(feature.id()));
                                SuiteScreen.this.refreshList();
                            }
                        }
                    });
            this.rowToggles.add(toggle);
            this.addSuiteWidget(toggle);
        }

        this.emptyLabel = this.addLabel(innerX, rowsTop, innerW, 12,
                Compat.translatable("espectral.suite.empty"), true);

        int pagerY = footerY - SuiteTheme.GAP - SuiteTheme.PAGER_H;
        int pagerW = 64;
        this.pagerPrev = this.addSuiteWidget(Compat.button(innerX, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.prev"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteScreen.this.page = Math.max(0, SuiteScreen.this.page - 1);
                        SuiteScreen.this.refreshList();
                    }
                }));
        this.pagerNext = this.addSuiteWidget(Compat.button(innerX + innerW - pagerW, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.next"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteScreen.this.page = Math.min(SuiteScreen.this.lastPages - 1, SuiteScreen.this.page + 1);
                        SuiteScreen.this.refreshList();
                    }
                }));
        this.pagerLabel = this.addLabel(innerX + pagerW + SuiteTheme.GAP, pagerY,
                innerW - 2 * (pagerW + SuiteTheme.GAP), SuiteTheme.PAGER_H,
                Compat.empty(), true);

        int footerW = (innerW - 3 * SuiteTheme.GAP) / 4;
        this.addSuiteWidget(Compat.button(innerX, footerY, footerW, SuiteTheme.FOOTER_H,
                Compat.translatable("espectral.suite.button.move"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.openHudEditor(Minecraft.getInstance(), SuiteScreen.this);
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + footerW + SuiteTheme.GAP, footerY,
                footerW, SuiteTheme.FOOTER_H,
                Compat.translatable("espectral.suite.button.reset"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.open(Minecraft.getInstance(), SuiteConfirmScreen.reset(SuiteScreen.this));
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + 2 * (footerW + SuiteTheme.GAP), footerY,
                footerW, SuiteTheme.FOOTER_H,
                Compat.translatable("espectral.suite.button.support"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        Compat.open(Minecraft.getInstance(), SuiteConfirmScreen.support(SuiteScreen.this));
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + 3 * (footerW + SuiteTheme.GAP), footerY,
                footerW, SuiteTheme.FOOTER_H,
                Compat.translatable("espectral.suite.button.done"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteScreen.this.onClose();
                    }
                }));

        this.refreshList();
    }

    @Override
    protected void paintAfterWidgets(Object gfx, int mouseX, int mouseY, float delta) {
        SuiteGear.paintGearOverlays(gfx, this);
        super.paintAfterWidgets(gfx, mouseX, mouseY, delta);
    }

    @Override
    public void paintSheet(Object gfx, int width, int height, Font font) {
        SuitePainter.paintSuite(gfx, this, width, height, font);
    }

    @Override
    public void onClose() {
        ClientConfig.getInstance().save();
        Minecraft minecraft = Minecraft.getInstance();
        if (parent != null && minecraft != null) {
            Compat.open(minecraft, parent);
            return;
        }
        super.onClose();
    }

    private void refreshList() {
        ClientConfig config = ClientConfig.getInstance();
        List<FeatureRegistry.Feature> filtered = filtered();
        int total = FeatureRegistry.all().size();
        this.lastPages = Math.max(1, (filtered.size() + this.pageSize - 1) / this.pageSize);
        this.page = Math.min(Math.max(0, this.page), this.lastPages - 1);
        this.slotFeatures.clear();
        for (int i = this.page * this.pageSize;
                i < filtered.size() && this.slotFeatures.size() < this.pageSize; i++) {
            this.slotFeatures.add(filtered.get(i));
        }

        boolean master = config.isSuiteEnabled();
        boolean liquidGlass = "liquido".equals(config.hudTheme());
        Component header = Compat.append(
                Compat.styled(Compat.translatable("espectral.suite.title"), SuiteTheme.accentFormat()),
                Compat.styled(Compat.literal(" \u00b7 " + filtered.size() + "/" + total), ChatFormatting.GRAY));
        this.headerLabel.setMessage(header);
        Compat.setButtonLabel(this.glassChip, Compat.translatable(liquidGlass
                ? "espectral.suite.glass.on" : "espectral.suite.glass.off"));
        Compat.setButtonLabel(this.masterChip, Compat.translatable(master
                ? "espectral.suite.master.on" : "espectral.suite.master.off"));

        for (int i = 0; i < this.pageSize; i++) {
            TextLabel label = this.rowLabels.get(i);
            Button toggle = this.rowToggles.get(i);
            Button gear = this.rowConfigs.get(i);
            if (i < this.slotFeatures.size()) {
                FeatureRegistry.Feature feature = this.slotFeatures.get(i);
                boolean on = config.isFeatureEnabledRaw(feature.id());
                label.setMessage(rowLabel(feature, on, master));
                label.visible = true;
                Compat.setButtonLabel(toggle, Compat.translatable(on
                        ? "espectral.suite.state.on" : "espectral.suite.state.off"));
                this.setTooltip(toggle, Compat.translatable(FeatureRegistry.descriptionKey(feature.id())));
                toggle.visible = true;
                boolean configurable = hasConfigScreen(feature.id());
                gear.visible = configurable;
                gear.active = configurable;
            } else {
                label.visible = false;
                toggle.visible = false;
                gear.visible = false;
            }
        }

        this.emptyLabel.visible = filtered.isEmpty();
        boolean paged = this.lastPages > 1;
        this.pagerPrev.visible = paged;
        this.pagerNext.visible = paged;
        this.pagerLabel.visible = paged;
        if (paged) {
            this.pagerLabel.setMessage(Compat.translatable("espectral.suite.page",
                    this.page + 1, this.lastPages));
        }

        for (int i = 0; i < this.categoryButtons.size(); i++) {
            this.categoryButtons.get(i).active = !this.categoryButtonIds.get(i).equals(this.category);
        }
    }

    private static boolean hasConfigScreen(String featureId) {
        return "cosmetics".equals(featureId) || "macros".equals(featureId)
                || "mediaplayer".equals(featureId);
    }

    private void openConfig(int slot) {
        if (slot >= this.slotFeatures.size()) return;
        String id = this.slotFeatures.get(slot).id();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        if ("cosmetics".equals(id)) {
            Compat.open(minecraft, new SuiteCosmeticsScreen(this));
        } else if ("macros".equals(id)) {
            Compat.open(minecraft, new SuiteMacrosScreen(this));
        } else if ("mediaplayer".equals(id)) {
            Compat.open(minecraft, new SuiteMediaScreen(this));
        }
    }

    private static Component rowLabel(FeatureRegistry.Feature feature, boolean on, boolean master) {
        Component label = Compat.append(
                Compat.translatable(FeatureRegistry.nameKey(feature.id())),
                Compat.literal(" "));
        label = Compat.append(label, Compat.styled(
                Compat.translatable(on ? "espectral.suite.state.on" : "espectral.suite.state.off"),
                on ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        if (!master) {
            label = Compat.append(label, Compat.literal(" "));
            label = Compat.append(label, Compat.styled(
                    Compat.translatable("espectral.suite.state.suppressed"), ChatFormatting.GRAY));
        }
        return label;
    }

    private List<FeatureRegistry.Feature> filtered() {
        List<FeatureRegistry.Feature> base = CATEGORY_ALL.equals(this.category)
                ? FeatureRegistry.all()
                : FeatureRegistry.byCategory(this.category);
        String needle = fold(this.search);
        if (needle.isEmpty()) {
            return new ArrayList<>(base);
        }
        List<FeatureRegistry.Feature> out = new ArrayList<>();
        for (FeatureRegistry.Feature feature : base) {
            String hay = fold(feature.id() + " "
                    + Compat.translatable(FeatureRegistry.nameKey(feature.id())).getString() + " "
                    + Compat.translatable(FeatureRegistry.descriptionKey(feature.id())).getString());
            if (hay.contains(needle)) {
                out.add(feature);
            }
        }
        return out;
    }

    private static String fold(String value) {
        String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
        return Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }
}
