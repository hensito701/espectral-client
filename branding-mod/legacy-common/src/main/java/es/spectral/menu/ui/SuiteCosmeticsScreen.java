package es.spectral.menu.ui;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.cosmetics.WardrobeBridge;

/**
 * Cosmetics configuration & wardrobe screen.
 */
public class SuiteCosmeticsScreen extends BaseSuiteScreen implements SuiteSheet {

    private enum Mode { LIST, EDIT }

    private static final String[] SLOTS = {"espalda", "cuello", "cabeza", "elitros"};
    private static final int COLS = 2;
    private static final int ROW_H = 20;
    private static final int SLOT_H = 20;
    private static final int CHIP_H = 18;
    private static final int MSG_H = 10;

    private final Screen parent;
    private Mode mode = Mode.LIST;
    private String editSlot = SLOTS[0];
    private int page;
    private int lastPages = 1;
    private int pageSize;
    private int paintedSerial = -1;

    private TextLabel headerLabel;
    private Button ownButton;
    private Button othersButton;
    private Button emotesButton;
    private Button physicsButton;
    private Button shareButton;
    private Button consentEmotesButton;
    private TextLabel messageLabel;

    private final List<Button> rowButtons = new ArrayList<>();
    private final List<String> chipIds = new ArrayList<>();
    private Button visibilityButton;
    private Button pagerPrev;
    private Button pagerNext;
    private TextLabel pagerLabel;

    public SuiteCosmeticsScreen(Screen parent) {
        super(Compat.translatable("espectral.cosmetics.title"));
        this.parent = parent;
    }

    public Screen parentScreen() {
        return parent;
    }

    @Override
    protected void init() {
        super.init();
        ClientConfig.getInstance().load();
        this.clearSuiteWidgets();
        this.rowButtons.clear();
        this.chipIds.clear();

        int innerX = SuiteTheme.panelX(this.width) + SuiteTheme.MARGIN;
        int innerW = SuiteTheme.panelWidth(this.width) - 2 * SuiteTheme.MARGIN;
        int footerY = SuiteTheme.footerY(this.height);
        int y = SuiteTheme.PANEL_TOP + SuiteTheme.PAD;

        this.headerLabel = this.addLabel(innerX, y, innerW, SuiteTheme.HEADER_H, Compat.empty(), false);
        y += SuiteTheme.HEADER_H + 2;

        if (this.mode == Mode.LIST) {
            initList(innerX, innerW, y, footerY);
        } else {
            initEdit(innerX, innerW, y, footerY);
        }
        WardrobeBridge.requestLoad();
        this.refresh();
    }

    private void initList(int innerX, int innerW, int y, int footerY) {
        int colGap = SuiteTheme.GAP;
        int colW = (innerW - colGap) / COLS;
        this.ownButton = localToggle(innerX, y, colW, "espectral.cosmetics.own", ClientConfig.COSMETICS_OWN);
        this.othersButton = localToggle(innerX + colW + colGap, y, colW,
                "espectral.cosmetics.others", ClientConfig.COSMETICS_OTHERS);
        y += ROW_H + 2;
        this.emotesButton = localToggle(innerX, y, colW, "espectral.cosmetics.emotes", ClientConfig.COSMETICS_EMOTES);
        this.physicsButton = localToggle(innerX + colW + colGap, y, colW,
                "espectral.cosmetics.physics", ClientConfig.COSMETICS_PHYSICS);
        y += ROW_H + 2;
        this.shareButton = bridgeButton(innerX, y, colW, "espectral.cosmetics.share", new Runnable() {
            @Override
            public void run() { SuiteCosmeticsScreen.this.toggleShare(); }
        });
        this.consentEmotesButton = bridgeButton(innerX + colW + colGap, y, colW,
                "espectral.cosmetics.consent.emotes", new Runnable() {
                    @Override
                    public void run() { SuiteCosmeticsScreen.this.toggleConsentEmotes(); }
                });
        y += ROW_H + 3;

        this.messageLabel = this.addLabel(innerX, y, innerW, MSG_H, Compat.empty(), false);
        y += MSG_H + 3;

        int room = footerY - y - SuiteTheme.GAP;
        int rows = Math.max(1, Math.min(SLOTS.length, room / SLOT_H));
        for (int i = 0; i < rows; i++) {
            final String slot = SLOTS[i];
            Button row = Compat.button(innerX, y + i * SLOT_H, innerW, SLOT_H - 2,
                    Compat.empty(), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            SuiteCosmeticsScreen.this.openSlot(slot);
                        }
                    });
            this.rowButtons.add(row);
            this.addSuiteWidget(row);
        }
        addFooter(innerX, innerW, footerY);
    }

    private void openSlot(String slot) {
        this.editSlot = slot;
        this.page = 0;
        this.mode = Mode.EDIT;
        this.rebuildSuiteWidgets();
    }

    private void initEdit(int innerX, int innerW, int y, int footerY) {
        this.messageLabel = this.addLabel(innerX, y, innerW, MSG_H, Compat.empty(), false);
        y += MSG_H + 3;

        this.visibilityButton = this.addSuiteWidget(Compat.button(innerX, y, innerW, ROW_H,
                Compat.empty(), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        ClientConfig config = ClientConfig.getInstance();
                        String key = ClientConfig.cosmeticsSlotKey(SuiteCosmeticsScreen.this.editSlot);
                        config.setCosmeticsState(key, !config.getCosmeticsState(key));
                        SuiteCosmeticsScreen.this.refresh();
                    }
                }));
        y += ROW_H + 3;

        int pagerY = footerY - SuiteTheme.PAGER_H - SuiteTheme.GAP;
        int chipRoom = pagerY - y - SuiteTheme.GAP;
        int rows = Math.max(1, Math.min(5, chipRoom / (CHIP_H + 3)));
        this.pageSize = rows * COLS;
        int chipW = (innerW - SuiteTheme.GAP) / COLS;
        for (int i = 0; i < this.pageSize; i++) {
            final int index = i;
            Button chip = Compat.button(
                    innerX + (i % COLS) * (chipW + SuiteTheme.GAP),
                    y + (i / COLS) * (CHIP_H + 3), chipW, CHIP_H,
                    Compat.empty(), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            SuiteCosmeticsScreen.this.pickChip(index);
                        }
                    });
            this.rowButtons.add(chip);
            this.addSuiteWidget(chip);
        }

        int pagerW = 40;
        this.pagerPrev = this.addSuiteWidget(Compat.button(innerX, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.prev"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteCosmeticsScreen.this.page = Math.max(0, SuiteCosmeticsScreen.this.page - 1);
                        SuiteCosmeticsScreen.this.refresh();
                    }
                }));
        this.pagerNext = this.addSuiteWidget(Compat.button(innerX + innerW - pagerW, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.next"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteCosmeticsScreen.this.page = Math.min(SuiteCosmeticsScreen.this.lastPages - 1, SuiteCosmeticsScreen.this.page + 1);
                        SuiteCosmeticsScreen.this.refresh();
                    }
                }));
        this.pagerLabel = this.addLabel(innerX + pagerW + SuiteTheme.GAP, pagerY,
                innerW - 2 * (pagerW + SuiteTheme.GAP), SuiteTheme.PAGER_H, Compat.empty(), true);

        addFooter(innerX, innerW, footerY);
    }

    private void backToList() {
        this.mode = Mode.LIST;
        this.page = 0;
        this.rebuildSuiteWidgets();
    }

    private void addFooter(int innerX, int innerW, int footerY) {
        this.addSuiteWidget(Compat.button(innerX, footerY, innerW, SuiteTheme.FOOTER_H,
                Compat.translatable("espectral.suite.back"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        if (SuiteCosmeticsScreen.this.mode == Mode.EDIT) {
                            SuiteCosmeticsScreen.this.backToList();
                        } else {
                            SuiteCosmeticsScreen.this.onClose();
                        }
                    }
                }));
    }

    private Button localToggle(int x, int y, int w, String fullKey, final String stateKey) {
        Button button = Compat.button(x, y, w, ROW_H, Compat.empty(), new Button.OnPress() {
            @Override
            public void onPress(Button b) {
                ClientConfig config = ClientConfig.getInstance();
                config.setCosmeticsState(stateKey, !config.getCosmeticsState(stateKey));
                SuiteCosmeticsScreen.this.refresh();
            }
        });
        this.setTooltip(button, Compat.translatable(fullKey));
        this.addSuiteWidget(button);
        return button;
    }

    private Button bridgeButton(int x, int y, int w, String fullKey, final Runnable onClick) {
        Button button = Compat.button(x, y, w, ROW_H, Compat.empty(), new Button.OnPress() {
            @Override
            public void onPress(Button b) { onClick.run(); }
        });
        this.setTooltip(button, Compat.translatable(fullKey));
        this.addSuiteWidget(button);
        return button;
    }

    private void toggleShare() {
        WardrobeBridge.Wardrobe view = WardrobeBridge.wardrobe();
        if (view == null || WardrobeBridge.busy()) return;
        JsonObject patch = new JsonObject();
        patch.addProperty("share", !view.share());
        WardrobeBridge.requestPatch(patch);
        refresh();
    }

    private void toggleConsentEmotes() {
        WardrobeBridge.Wardrobe view = WardrobeBridge.wardrobe();
        if (view == null || WardrobeBridge.busy()) return;
        JsonObject patch = new JsonObject();
        patch.addProperty("emotes", !view.emotes());
        WardrobeBridge.requestPatch(patch);
        refresh();
    }

    private void equip(String slot, String itemId) {
        WardrobeBridge.Wardrobe view = WardrobeBridge.wardrobe();
        if (view == null || WardrobeBridge.busy()) return;
        JsonObject loadout = new JsonObject();
        for (WardrobeBridge.Slot s : view.slots()) {
            String worn = view.loadout().get(s.id());
            if (s.id().equals(slot)) {
                if (itemId == null || itemId.isEmpty()) loadout.add(s.id(), JsonNull.INSTANCE);
                else loadout.addProperty(s.id(), itemId);
            } else if (worn == null) {
                loadout.add(s.id(), JsonNull.INSTANCE);
            } else {
                loadout.addProperty(s.id(), worn);
            }
        }
        JsonObject patch = new JsonObject();
        patch.add("loadout", loadout);
        WardrobeBridge.requestPatch(patch);
        refresh();
    }

    private void pickChip(int index) {
        if (index >= this.chipIds.size()) return;
        equip(this.editSlot, this.chipIds.get(index));
    }

    @Override
    public void tick() {
        super.tick();
        if (WardrobeBridge.serial() != this.paintedSerial) {
            this.refresh();
        }
    }

    private void refresh() {
        this.paintedSerial = WardrobeBridge.serial();
        WardrobeBridge.Wardrobe view = WardrobeBridge.wardrobe();
        boolean usable = view != null && WardrobeBridge.reachable();
        boolean mvp = view != null && view.mvp();
        int innerW = SuiteTheme.panelWidth(this.width) - 2 * SuiteTheme.MARGIN;

        if (this.headerLabel != null) {
            Component header = Compat.styled(Compat.translatable("espectral.cosmetics.title"),
                    SuiteTheme.accentFormat());
            if (this.mode == Mode.EDIT) {
                header = Compat.append(header, Compat.styled(
                        Compat.literal("   \u00B7   " + slotLabel(this.editSlot)), ChatFormatting.GRAY));
            }
            this.headerLabel.setMessage(header);
        }

        if (this.mode == Mode.LIST) {
            refreshList(view, usable, mvp, innerW);
        } else {
            refreshEdit(view, usable, mvp);
        }
        refreshMessage(view, usable, mvp);
    }

    private void refreshList(WardrobeBridge.Wardrobe view, boolean usable, boolean mvp, int innerW) {
        Compat.setButtonLabel(this.ownButton, labeled("espectral.cosmetics.short.own", ClientConfig.COSMETICS_OWN));
        Compat.setButtonLabel(this.othersButton, labeled("espectral.cosmetics.short.others", ClientConfig.COSMETICS_OTHERS));
        Compat.setButtonLabel(this.emotesButton, labeled("espectral.cosmetics.short.emotes", ClientConfig.COSMETICS_EMOTES));
        Compat.setButtonLabel(this.physicsButton, labeled("espectral.cosmetics.short.physics", ClientConfig.COSMETICS_PHYSICS));

        boolean switches = usable && !WardrobeBridge.busy();
        Compat.setButtonLabel(this.shareButton, switchCaption("espectral.cosmetics.short.share", view != null && view.share()));
        this.shareButton.active = switches;
        Compat.setButtonLabel(this.consentEmotesButton, switchCaption("espectral.cosmetics.short.consent", view != null && view.emotes()));
        this.consentEmotesButton.active = switches;

        for (int i = 0; i < this.rowButtons.size(); i++) {
            Button row = this.rowButtons.get(i);
            Compat.setButtonLabel(row, slotCaption(SLOTS[i], innerW));
            this.setTooltip(row, Compat.translatable(usable && mvp
                    ? "espectral.cosmetics.equip.hint"
                    : usable ? "espectral.cosmetics.mvp" : "espectral.cosmetics.offline"));
            row.active = usable && mvp;
        }
    }

    private void refreshEdit(WardrobeBridge.Wardrobe view, boolean usable, boolean mvp) {
        String visibilityKey = ClientConfig.cosmeticsSlotKey(this.editSlot);
        boolean shown = ClientConfig.getInstance().getCosmeticsState(visibilityKey);
        Compat.setButtonLabel(this.visibilityButton, Compat.append(
                Compat.append(Compat.translatable("espectral.cosmetics.visible"), Compat.literal("   \u00B7   ")),
                Compat.styled(Compat.translatable(shown ? "espectral.suite.state.on" : "espectral.suite.state.off"),
                        shown ? ChatFormatting.GREEN : ChatFormatting.GRAY)));

        List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add("");
        names.add(Compat.translatable("espectral.cosmetics.none").getString());
        if (view != null) {
            for (WardrobeBridge.Slot s : view.slots()) {
                if (!s.id().equals(this.editSlot)) continue;
                for (WardrobeBridge.Item item : s.items()) {
                    ids.add(item.id());
                    names.add(itemName(item));
                }
            }
        }
        this.lastPages = Math.max(1, (ids.size() + this.pageSize - 1) / this.pageSize);
        this.page = Math.min(Math.max(0, this.page), this.lastPages - 1);
        String worn = view == null ? null : view.loadout().get(this.editSlot);
        boolean equip = usable && mvp && !WardrobeBridge.busy();

        this.chipIds.clear();
        for (int i = 0; i < this.rowButtons.size(); i++) {
            Button chip = this.rowButtons.get(i);
            int source = this.page * this.pageSize + i;
            if (source >= ids.size()) {
                chip.visible = false;
                continue;
            }
            String id = ids.get(source);
            String name = names.get(source);
            boolean equipped = id.isEmpty() ? worn == null : id.equals(worn);
            this.chipIds.add(id);
            chip.visible = true;
            chip.active = equip && !equipped;
            Compat.setButtonLabel(chip, chipCaption(name, equipped));
            this.setTooltip(chip, Compat.literal(name));
        }
        boolean paged = this.lastPages > 1;
        this.pagerPrev.visible = paged;
        this.pagerNext.visible = paged;
        this.pagerLabel.visible = paged;
        if (paged) {
            this.pagerLabel.setMessage(Compat.translatable("espectral.suite.page",
                    this.page + 1, this.lastPages));
        }
    }

    private void refreshMessage(WardrobeBridge.Wardrobe view, boolean usable, boolean mvp) {
        String errorKey = WardrobeBridge.errorKey();
        if (errorKey != null) {
            this.messageLabel.setMessage(Compat.styled(Compat.translatable(errorKey), ChatFormatting.RED));
            return;
        }
        String key;
        ChatFormatting colour = ChatFormatting.GRAY;
        if (view == null) {
            key = WardrobeBridge.configured() ? "espectral.cosmetics.loading" : "espectral.cosmetics.offline";
        } else if (!usable) {
            key = "espectral.cosmetics.offline";
        } else if (!mvp) {
            key = "espectral.cosmetics.mvp";
            colour = SuiteTheme.accentFormat();
        } else if (this.mode == Mode.EDIT) {
            key = "espectral.cosmetics.equip.hint";
        } else {
            key = "espectral.cosmetics.wardrobe.hint";
        }
        this.messageLabel.setMessage(Compat.styled(Compat.translatable(key), colour));
    }

    private static Component labeled(String shortKey, String stateKey) {
        return switchCaption(shortKey, ClientConfig.getInstance().getCosmeticsState(stateKey));
    }

    private static Component switchCaption(String shortKey, boolean on) {
        return Compat.append(
                Compat.append(Compat.translatable(shortKey), Compat.literal("   \u00B7   ")),
                Compat.styled(Compat.translatable(on ? "espectral.suite.state.on" : "espectral.suite.state.off"),
                        on ? ChatFormatting.GREEN : ChatFormatting.GRAY));
    }

    private static Component chipCaption(String name, boolean equipped) {
        return Compat.styled(Compat.literal(equipped ? "\u2713 " + name : name),
                equipped ? SuiteTheme.accentFormat() : ChatFormatting.WHITE);
    }

    private Component slotCaption(String slot, int innerW) {
        String label = slotLabel(slot);
        String head = label + "   ";
        String worn = null;
        WardrobeBridge.Wardrobe view = WardrobeBridge.wardrobe();
        if (view != null) {
            String id = view.loadout().get(slot);
            if (id != null) {
                worn = id;
                for (WardrobeBridge.Slot s : view.slots()) {
                    if (!s.id().equals(slot)) continue;
                    for (WardrobeBridge.Item item : s.items()) {
                        if (item.id().equals(id)) {
                            worn = itemName(item);
                            break;
                        }
                    }
                }
            }
        }
        Component out = Compat.styled(Compat.literal(head), SuiteTheme.accentFormat());
        String text = worn == null ? Compat.translatable("espectral.cosmetics.none").getString() : worn;
        int room = innerW - 18 - this.font.width(head);
        return Compat.append(out, Compat.styled(Compat.literal(trimTo(text, room)),
                worn == null ? ChatFormatting.GRAY : ChatFormatting.WHITE));
    }

    private static String slotLabel(String slot) {
        return Compat.translatable("espectral.slot." + slot).getString();
    }

    private static String itemName(WardrobeBridge.Item item) {
        boolean es = Compat.languageCode(Minecraft.getInstance()).startsWith("es");
        String name = es ? item.es() : item.en();
        if (name == null) name = es ? item.en() : item.es();
        return name == null ? item.id() : name;
    }

    private String trimTo(String text, int width) {
        if (text == null || width <= 0) return "";
        if (this.font.width(text) <= width) return text;
        return Compat.substrByWidth(this.font, text, Math.max(0, width - this.font.width("\u2026"))) + "\u2026";
    }

    @Override
    public void onClose() {
        ClientConfig.getInstance().save();
        if (this.mode == Mode.EDIT) {
            this.backToList();
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (parent != null && minecraft != null) {
            Compat.open(minecraft, parent);
            return;
        }
        super.onClose();
    }

    @Override
    public void paintSheet(Object gfx, int width, int height, Font font) {
        SuitePainter.paintSheet(gfx, width, height);
    }
}
