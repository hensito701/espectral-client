package es.spectral.menu.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.lwjgl.glfw.GLFW;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.MacroEngine;

/**
 * In-game macro editor, opened from the gear button on the Suite's Macros row.
 */
public class SuiteMacrosScreen extends BaseSuiteScreen implements SuiteSheet {

    private enum Mode { LIST, EDIT }

    private static final int HEADER_H = SuiteTheme.HEADER_H;
    private static final int ROW_H = SuiteTheme.ROW_H;
    private static final int FIELD_H = 18;
    private static final int BUTTON_H = SuiteTheme.FOOTER_H;

    private final Screen parent;
    private Mode mode = Mode.LIST;

    private int page;
    private int pageSize = 5;
    private int lastPages = 1;
    private final List<Button> rowButtons = new ArrayList<>();
    private final List<ClientConfig.MacroConfig> rowMacros = new ArrayList<>();
    private TextLabel emptyLabel;
    private Button pagerPrev;
    private Button pagerNext;
    private TextLabel pagerLabel;
    private TextLabel headerLabel;
    private TextLabel statusLabel;

    private String draftId;
    private String draftName = "";
    private String draftKey = "";
    private String draftText = "";
    private boolean captureActive;
    private boolean confirmPending;
    private Button keyButton;
    private Button saveButton;
    private Button deleteButton;

    private Component lastStatus;
    private boolean lastStatusIsError;

    public SuiteMacrosScreen(Screen parent) {
        super(Compat.translatable("espectral.macros.title"));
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
        this.rowMacros.clear();

        int innerX = SuiteTheme.panelX(this.width) + SuiteTheme.MARGIN;
        int innerW = SuiteTheme.panelWidth(this.width) - 2 * SuiteTheme.MARGIN;
        int y = SuiteTheme.PANEL_TOP + SuiteTheme.PAD;

        this.headerLabel = this.addLabel(innerX, y, innerW, HEADER_H, Compat.empty(), false);
        y += HEADER_H + 2;

        int footerY = SuiteTheme.footerY(this.height);
        if (this.mode == Mode.LIST) {
            initList(innerX, innerW, y, footerY);
        } else {
            initEdit(innerX, innerW, y, footerY);
        }
        this.refresh();
    }

    private void initList(int innerX, int innerW, int rowsTop, int footerY) {
        int rowsBottom = footerY - SuiteTheme.GAP - SuiteTheme.PAGER_H - 2;
        this.pageSize = Math.max(1, (rowsBottom - rowsTop) / ROW_H);
        for (int i = 0; i < this.pageSize; i++) {
            final int slot = i;
            Button row = Compat.button(innerX, rowsTop + i * ROW_H, innerW, ROW_H - 2,
                    Compat.empty(), new Button.OnPress() {
                        @Override
                        public void onPress(Button b) {
                            SuiteMacrosScreen.this.editSlot(slot);
                        }
                    });
            this.rowButtons.add(row);
            this.addSuiteWidget(row);
        }

        this.emptyLabel = this.addLabel(innerX, rowsTop + 4, innerW, 12,
                Compat.translatable("espectral.macros.empty"), true);

        int pagerY = footerY - SuiteTheme.GAP - SuiteTheme.PAGER_H;
        int pagerW = 40;
        this.pagerPrev = this.addSuiteWidget(Compat.button(innerX, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.prev"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.page = Math.max(0, SuiteMacrosScreen.this.page - 1);
                        SuiteMacrosScreen.this.refresh();
                    }
                }));
        this.pagerNext = this.addSuiteWidget(Compat.button(innerX + innerW - pagerW, pagerY, pagerW, SuiteTheme.PAGER_H,
                Compat.translatable("espectral.suite.button.next"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.page = Math.min(SuiteMacrosScreen.this.lastPages - 1, SuiteMacrosScreen.this.page + 1);
                        SuiteMacrosScreen.this.refresh();
                    }
                }));
        this.pagerLabel = this.addLabel(innerX + pagerW + SuiteTheme.GAP, pagerY,
                innerW - 2 * (pagerW + SuiteTheme.GAP), SuiteTheme.PAGER_H, Compat.empty(), true);

        int btnW = (innerW - SuiteTheme.GAP) / 2;
        this.addSuiteWidget(Compat.button(innerX, footerY, btnW, BUTTON_H,
                Compat.translatable("espectral.macros.add"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.startNew();
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + btnW + SuiteTheme.GAP, footerY, btnW, BUTTON_H,
                Compat.translatable("espectral.suite.back"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.onClose();
                    }
                }));
    }

    private void refreshListWidgets() {
        ClientConfig config = ClientConfig.getInstance();
        List<ClientConfig.MacroConfig> all = config.getMacros();
        this.lastPages = Math.max(1, (all.size() + this.pageSize - 1) / this.pageSize);
        this.page = Math.min(Math.max(0, this.page), this.lastPages - 1);
        this.rowMacros.clear();
        for (int i = this.page * this.pageSize;
                i < all.size() && this.rowMacros.size() < this.pageSize; i++) {
            this.rowMacros.add(all.get(i));
        }
        for (int i = 0; i < this.rowButtons.size(); i++) {
            Button button = this.rowButtons.get(i);
            if (i < this.rowMacros.size()) {
                ClientConfig.MacroConfig macro = this.rowMacros.get(i);
                Compat.setButtonLabel(button, rowCaption(macro));
                this.setTooltip(button, Compat.literal(macroSummary(macro)));
                button.active = true;
                button.visible = true;
            } else {
                button.visible = false;
            }
        }
        this.emptyLabel.visible = all.isEmpty();
        boolean paged = this.lastPages > 1;
        this.pagerPrev.visible = paged;
        this.pagerNext.visible = paged;
        this.pagerLabel.visible = paged;
        if (paged) {
            this.pagerLabel.setMessage(Compat.translatable("espectral.suite.page",
                    this.page + 1, this.lastPages));
        }
    }

    private static Component rowCaption(ClientConfig.MacroConfig macro) {
        Component out = Compat.append(
                Compat.append(
                        Compat.styled(Compat.literal("["), ChatFormatting.GRAY),
                        Compat.styled(MacroEngine.keyDisplayName(macro.keybind), SuiteTheme.accentFormat())),
                Compat.styled(Compat.literal("] "), ChatFormatting.GRAY));
        String text = firstActionText(macro);
        return Compat.append(out, Compat.styled(
                Compat.literal(truncate(text, 32)),
                text.startsWith("/") ? ChatFormatting.YELLOW : ChatFormatting.WHITE));
    }

    private static String macroSummary(ClientConfig.MacroConfig macro) {
        String name = macro.name == null || macro.name.trim().isEmpty() ? macro.id : macro.name;
        return name + " \u00B7 " + macro.keybind + " \u00B7 " + firstActionText(macro);
    }

    private static String firstActionText(ClientConfig.MacroConfig macro) {
        if (macro.actions == null || macro.actions.isEmpty()) return "";
        String text = macro.actions.get(0).text;
        return text == null ? "" : text;
    }

    private static String truncate(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 1)) + "\u2026";
    }

    private void initEdit(int innerX, int innerW, int y, int footerY) {
        int labelW = 62;
        int fieldX = innerX + labelW + SuiteTheme.GAP;
        int fieldW = innerW - labelW - SuiteTheme.GAP;

        this.addLabel(innerX, y + 4, labelW, 12, Compat.translatable("espectral.macros.name"), false);
        final String nameHint = Compat.translatable("espectral.macros.name.hint").getString();
        final EditBox nameBox = Compat.editBox(this.font, fieldX, y, fieldW, FIELD_H,
                Compat.translatable("espectral.macros.name"));
        nameBox.setMaxLength(ClientConfig.MAX_MACRO_NAME);
        nameBox.setValue(this.draftName);
        nameBox.setSuggestion(this.draftName.isEmpty() ? nameHint : "");
        nameBox.setResponder(new Consumer<String>() {
            @Override
            public void accept(String value) {
                SuiteMacrosScreen.this.draftName = value;
                nameBox.setSuggestion(value == null || value.isEmpty() ? nameHint : "");
            }
        });
        this.addSuiteWidget(nameBox);
        y += FIELD_H + 3;

        this.addLabel(innerX, y + 4, labelW, 12, Compat.translatable("espectral.macros.key"), false);
        this.keyButton = Compat.button(fieldX, y, fieldW, BUTTON_H, Compat.empty(), new Button.OnPress() {
            @Override
            public void onPress(Button b) {
                SuiteMacrosScreen.this.captureActive = !SuiteMacrosScreen.this.captureActive;
                if (SuiteMacrosScreen.this.captureActive) SuiteMacrosScreen.this.confirmPending = false;
                SuiteMacrosScreen.this.refresh();
            }
        });
        this.setTooltip(this.keyButton, Compat.translatable("espectral.macros.key.hint"));
        this.addSuiteWidget(this.keyButton);
        y += BUTTON_H + 3;

        this.addLabel(innerX, y + 4, labelW, 12, Compat.translatable("espectral.macros.text"), false);
        final String textHint = Compat.translatable("espectral.macros.text.hint").getString();
        final EditBox textBox = Compat.editBox(this.font, fieldX, y, fieldW, FIELD_H,
                Compat.translatable("espectral.macros.text"));
        textBox.setMaxLength(ClientConfig.MAX_MACRO_TEXT);
        textBox.setValue(this.draftText);
        textBox.setSuggestion(this.draftText.isEmpty() ? textHint : "");
        textBox.setResponder(new Consumer<String>() {
            @Override
            public void accept(String value) {
                SuiteMacrosScreen.this.draftText = value;
                textBox.setSuggestion(value == null || value.isEmpty() ? textHint : "");
                SuiteMacrosScreen.this.confirmPending = false;
            }
        });
        this.addSuiteWidget(textBox);
        y += FIELD_H + 3;

        this.statusLabel = this.addLabel(innerX, y, innerW, 12, Compat.empty(), false);

        int btnW = (innerW - 2 * SuiteTheme.GAP) / 3;
        this.saveButton = this.addSuiteWidget(Compat.button(innerX, footerY, btnW, BUTTON_H,
                Compat.translatable("espectral.macros.save"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.saveDraft();
                    }
                }));
        this.deleteButton = this.addSuiteWidget(Compat.button(innerX + btnW + SuiteTheme.GAP, footerY, btnW, BUTTON_H,
                Compat.translatable("espectral.macros.delete"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.confirmDelete();
                    }
                }));
        this.addSuiteWidget(Compat.button(innerX + 2 * (btnW + SuiteTheme.GAP), footerY, btnW, BUTTON_H,
                Compat.translatable("espectral.macros.cancel"), new Button.OnPress() {
                    @Override
                    public void onPress(Button b) {
                        SuiteMacrosScreen.this.backToList();
                    }
                }));

        this.deleteButton.active = this.draftId != null;
    }

    private void refreshEditWidgets() {
        Component keyLabel;
        if (this.captureActive) {
            keyLabel = Compat.styled(Compat.translatable("espectral.macros.key.capture"), SuiteTheme.accentFormat());
        } else if (this.draftKey == null || this.draftKey.isEmpty()) {
            keyLabel = Compat.styled(Compat.translatable("espectral.macros.key.capture"), ChatFormatting.GRAY);
        } else {
            keyLabel = Compat.styled(MacroEngine.keyDisplayName(this.draftKey), SuiteTheme.accentFormat());
        }
        Compat.setButtonLabel(this.keyButton, keyLabel);
        Compat.setButtonLabel(this.saveButton, Compat.translatable(this.confirmPending
                ? "espectral.macros.confirm" : "espectral.macros.save"));
    }

    private void startNew() {
        this.mode = Mode.EDIT;
        this.draftId = null;
        this.draftName = "";
        this.draftKey = "";
        this.draftText = "";
        this.captureActive = false;
        this.confirmPending = false;
        this.lastStatus = null;
        this.rebuildSuiteWidgets();
    }

    private void editSlot(int slot) {
        if (slot >= this.rowMacros.size()) return;
        ClientConfig.MacroConfig macro = this.rowMacros.get(slot);
        this.mode = Mode.EDIT;
        this.draftId = macro.id;
        this.draftName = macro.name;
        this.draftKey = macro.keybind;
        this.draftText = firstActionText(macro);
        this.captureActive = false;
        this.confirmPending = false;
        this.lastStatus = null;
        this.rebuildSuiteWidgets();
    }

    private void backToList() {
        this.mode = Mode.LIST;
        this.captureActive = false;
        this.confirmPending = false;
        this.lastStatus = null;
        this.rebuildSuiteWidgets();
    }

    private void saveDraft() {
        String text = this.draftText == null ? "" : this.draftText.trim();
        if (text.isEmpty()) {
            this.setStatus(Compat.translatable("espectral.macros.needtext"), true);
            return;
        }
        if (this.draftKey == null || this.draftKey.isEmpty()) {
            this.setStatus(Compat.translatable("espectral.macros.needkey"), true);
            return;
        }
        if (MacroEngine.isReserved(MacroEngine.keyCode(this.draftKey))) {
            this.setStatus(Compat.translatable("espectral.macros.reserved"), true);
            return;
        }
        MacroEngine.Conflict conflict = MacroEngine.findConflict(this.draftKey, this.draftId);
        if (conflict != null) {
            if (conflict.fromMacro()) {
                this.setStatus(Compat.translatable("espectral.macros.dupkey", conflict.label()), true);
                return;
            }
            if (!this.confirmPending) {
                this.confirmPending = true;
                this.setStatus(Compat.translatable("espectral.macros.conflict", conflict.label()), true);
                return;
            }
        }

        String name = this.draftName == null ? "" : this.draftName.trim();
        if (name.isEmpty()) name = deriveName(text);
        String id = this.draftId != null ? this.draftId
                : ClientConfig.getInstance().newMacroId(name);
        boolean ok = ClientConfig.getInstance().putMacro(id, name, this.draftKey,
                text.startsWith("/") ? "command" : "chat", text);
        if (!ok) {
            this.setStatus(Compat.translatable("espectral.macros.full", ClientConfig.MAX_MACROS), true);
            return;
        }
        this.backToList();
    }

    private static String deriveName(String text) {
        String base = text.startsWith("/") ? text.substring(1) : text;
        base = base.trim();
        if (base.isEmpty()) base = "macro";
        return base.length() <= ClientConfig.MAX_MACRO_NAME
                ? base : base.substring(0, ClientConfig.MAX_MACRO_NAME);
    }

    private void confirmDelete() {
        if (this.draftId == null) return;
        String label = this.draftName == null || this.draftName.trim().isEmpty()
                ? this.draftId : this.draftName;
        final String id = this.draftId;
        Compat.open(this.minecraft, new SuiteConfirmScreen(this,
                "espectral.macros.delete.title",
                "espectral.macros.delete.message",
                "espectral.macros.delete.confirm",
                new Runnable() {
                    @Override
                    public void run() {
                        ClientConfig.getInstance().removeMacro(id);
                        Minecraft minecraft = Minecraft.getInstance();
                        if (minecraft != null) {
                            Compat.open(minecraft, new SuiteMacrosScreen(SuiteMacrosScreen.this.parent));
                        }
                    }
                },
                label));
    }

    private void setStatus(Component text, boolean error) {
        this.lastStatus = text;
        this.lastStatusIsError = error;
        this.refresh();
    }

    private void refresh() {
        if (this.headerLabel != null) {
            String titleKey = this.mode == Mode.EDIT
                    ? (this.draftId != null ? "espectral.macros.edit" : "espectral.macros.new")
                    : "espectral.macros.title";
            int count = ClientConfig.getInstance().getMacros().size();
            Component header = Compat.append(
                    Compat.styled(Compat.translatable(titleKey), SuiteTheme.accentFormat()),
                    Compat.styled(Compat.literal("  " + count + "/" + ClientConfig.MAX_MACROS), ChatFormatting.GRAY));
            this.headerLabel.setMessage(header);
        }
        if (this.mode == Mode.LIST) {
            this.refreshListWidgets();
        } else {
            this.refreshEditWidgets();
            if (this.statusLabel != null) {
                if (this.lastStatus == null) {
                    this.statusLabel.setMessage(Compat.styled(
                            Compat.translatable("espectral.macros.key.hint"), ChatFormatting.GRAY));
                } else {
                    this.statusLabel.setMessage(Compat.styled(this.lastStatus,
                            this.lastStatusIsError ? SuiteTheme.accentFormat() : ChatFormatting.GRAY));
                }
            }
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (this.captureActive) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                this.captureActive = false;
                this.refresh();
                return true;
            }
            if (MacroEngine.isReserved(keyCode)) {
                this.setStatus(Compat.translatable("espectral.macros.reserved"), true);
                return true;
            }
            String stored = MacroEngine.keybindFor(keyCode);
            if (stored.isEmpty()) {
                this.setStatus(Compat.translatable("espectral.macros.needkey"), true);
                return true;
            }
            this.draftKey = stored;
            this.captureActive = false;
            this.confirmPending = false;
            this.lastStatus = null;
            this.refresh();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        ClientConfig.getInstance().save();
        if (this.mode == Mode.EDIT) {
            this.backToList();
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (this.parent != null && minecraft != null) {
            Compat.open(minecraft, this.parent);
            return;
        }
        super.onClose();
    }

    @Override
    public void paintSheet(Object gfx, int width, int height, Font font) {
        SuitePainter.paintSheet(gfx, width, height);
    }
}
