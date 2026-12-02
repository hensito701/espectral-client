package es.spectral.menu.ruta;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.mixin.SelectionListAccess;

/**
 * The Ruta Espectral toggle column right of the multiplayer server list.
 */
public final class RutaRouteIcon {

    private static final int SIZE = 20;
    private static final int COLUMN_OFFSET = 18;
    private static final int INSET = 4;
    private static final int GLYPH = 12;

    private static final int FILL = 0xAA000000;
    private static final int FILL_HOVER = 0xCC000000;
    private static final int EDGE = 0xFF6A6A72;
    private static final int EDGE_HOVER = 0xFFB0B0B8;

    private static final int ON = 0xFFFFC24B;
    private static final int OFF = 0xFF8A8A92;
    private static final int BLOCKED = 0xFFFF5555;

    private RutaRouteIcon() {}

    public static void paintColumn(Object gfx, Font font, ServerSelectionList list,
            int mouseX, int mouseY) {
        if (gfx == null || font == null || list == null || !columnFits(list)) {
            return;
        }
        SelectionListAccess acc = (SelectionListAccess) list;
        boolean available = Ruta.isAvailable();
        int hovered = buttonIndexAt(list, mouseX, mouseY);
        int x = colX(list);
        int top = acc.espectral$y0();
        int bottom = acc.espectral$y1();
        Component tip = null;

        Compat.uiScissor(gfx, acc.espectral$x0(), top, acc.espectral$x1(), bottom);
        int count = list.children().size();
        for (int i = 0; i < count; i++) {
            int y = buttonY(acc, i);
            if (y + SIZE <= top || y >= bottom) {
                continue;
            }
            ServerData data = onlineData(list.children().get(i));
            String key = data == null ? null : Ruta.key(data.ip);
            if (key == null || !Ruta.isEligible(key)) {
                continue;
            }
            boolean routed = ClientConfig.getInstance().isRutaRouted(key);
            if (!routed && !available) {
                continue;
            }
            boolean hover = i == hovered;
            paintButton(gfx, x, y, routed, available, hover);
            if (hover) {
                tip = tooltip(routed, available);
            }
        }
        Compat.uiScissorEnd(gfx);
        if (tip != null) {
            Compat.uiTooltip(gfx, font, tip, mouseX, mouseY);
        }
    }

    public static boolean clickColumn(ServerSelectionList list, double mouseX, double mouseY,
            int button) {
        if (list == null || (button != 0 && button != 1)) {
            return false;
        }
        int i = buttonIndexAt(list, mouseX, mouseY);
        if (i < 0) {
            return false;
        }
        ServerData data = onlineData(list.children().get(i));
        String key = data == null ? null : Ruta.key(data.ip);
        if (key == null || !Ruta.isEligible(key)) {
            return false;
        }
        boolean routed = ClientConfig.getInstance().isRutaRouted(key);
        if (!routed && !Ruta.isAvailable()) {
            return false;
        }
        Ruta.setRouted(data.ip, !routed);
        Compat.resetServerPing(data);
        Minecraft.getInstance().getSoundManager()
                .play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        return true;
    }

    private static int colX(ServerSelectionList list) {
        SelectionListAccess acc = (SelectionListAccess) list;
        return acc.espectral$getRowLeft() + list.getRowWidth() + COLUMN_OFFSET;
    }

    private static boolean columnFits(ServerSelectionList list) {
        SelectionListAccess acc = (SelectionListAccess) list;
        return colX(list) + SIZE <= acc.espectral$x1();
    }

    private static int buttonY(SelectionListAccess acc, int i) {
        return (acc.espectral$getRowTop(i) + acc.espectral$getRowBottom(i)) / 2 - SIZE / 2;
    }

    private static int buttonIndexAt(ServerSelectionList list, double mouseX, double mouseY) {
        if (!columnFits(list)) {
            return -1;
        }
        SelectionListAccess acc = (SelectionListAccess) list;
        int x = colX(list);
        if (mouseX < x || mouseX >= x + SIZE) {
            return -1;
        }
        int top = acc.espectral$y0();
        int bottom = acc.espectral$y1();
        if (mouseY < top || mouseY >= bottom) {
            return -1;
        }
        int count = list.children().size();
        for (int i = 0; i < count; i++) {
            int y = buttonY(acc, i);
            if (mouseY >= y && mouseY < y + SIZE) {
                return i;
            }
        }
        return -1;
    }

    private static ServerData onlineData(Object entry) {
        if (entry instanceof ServerSelectionList.OnlineServerEntry) {
            return ((ServerSelectionList.OnlineServerEntry) entry).getServerData();
        }
        return null;
    }

    private static void paintButton(Object gfx, int x, int y, boolean routed, boolean available,
            boolean hover) {
        int accent = routed ? (available ? ON : BLOCKED) : OFF;
        Compat.uiFill(gfx, x, y, x + SIZE, y + SIZE, hover ? FILL_HOVER : FILL);
        Compat.uiOutline(gfx, x, y, SIZE, SIZE, routed ? accent : (hover ? EDGE_HOVER : EDGE));
        int gx = x + INSET;
        int gy = y + INSET;
        Compat.uiFill(gfx, gx, gy + GLYPH - 3, gx + 3, gy + GLYPH, accent);
        Compat.uiFill(gfx, gx + 3, gy + GLYPH - 2, gx + 6, gy + GLYPH - 1, accent);
        Compat.uiFill(gfx, gx + 5, gy + 1, gx + 6, gy + GLYPH - 1, accent);
        Compat.uiFill(gfx, gx + 6, gy + 1, gx + GLYPH - 3, gy + 2, accent);
        Compat.uiFill(gfx, gx + GLYPH - 3, gy, gx + GLYPH, gy + 3, accent);
    }

    private static Component tooltip(boolean routed, boolean available) {
        String state = routed ? (available ? "on" : "blocked") : "off";
        return Compat.append(
                Compat.append(
                        Compat.translatable("espectral.ruta.tooltip." + state),
                        Compat.literal("\n")),
                Compat.styled(Compat.translatable("espectral.ruta.tooltip.note"), ChatFormatting.DARK_GRAY));
    }
}
