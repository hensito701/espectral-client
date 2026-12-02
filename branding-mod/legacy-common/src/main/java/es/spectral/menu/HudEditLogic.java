package es.spectral.menu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import es.spectral.menu.media.MediaHudCard;

/** Shared logic for the drag-to-move HUD overlay editor (Java 8 port). */
public final class HudEditLogic {

    public static final class EditBlock {
        public final String id;
        public final String label;
        public final List<HudEngine.Row> rows;
        public int x, y, w, h;

        EditBlock(String id, String label, List<HudEngine.Row> rows) {
            this.id = id;
            this.label = label;
            this.rows = rows;
        }

        public boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    public static int rowHeight(HudEngine.Row row) {
        return row.icon != null ? Math.max(HudLayout.LINE_PITCH, row.icon.size() + 2)
                                : HudLayout.LINE_PITCH;
    }

    public static int rowWidth(Font font, HudEngine.Row row) {
        int w = font.width(row.text);
        if (row.icon != null) w += row.icon.size() + 3;
        return w;
    }

    private static String labelOf(String id) {
        switch (id) {
            case "fpsping": return "FPS / Ping";
            case "coords": return "Coordenadas";
            case "healthstatus": return "Salud";
            case "armorstatus": return "Armadura";
            case "potionstatus": return "Pociones";
            case "mediahud": return Compat.tr("espectral.media.nowplaying").getString();
            default: return id;
        }
    }

    private static HudEngine.Row sampleOf(String id) {
        switch (id) {
            case "fpsping": return new HudEngine.Row("FPS: 240 | Ping: 12 ms", null);
            case "coords": return new HudEngine.Row("XYZ: 128.5 / 64.0 / -256.2 [Norte]", null);
            case "healthstatus": return new HudEngine.Row("Salud: 20.0/20.0", HudIcon.heart(HudIcon.Heart.NORMAL));
            case "armorstatus": return new HudEngine.Row("Casco: 363/363", HudIcon.item(new ItemStack(Items.DIAMOND_HELMET)));
            case "potionstatus": return new HudEngine.Row("Velocidad II 0:42", HudIcon.effect(MobEffects.MOVEMENT_SPEED));
            default: return new HudEngine.Row(id, null);
        }
    }

    private final List<EditBlock> blocks = new ArrayList<>();
    private EditBlock dragging;
    private int dragOffX;
    private int dragOffY;

    public void rebuild(Minecraft minecraft, Font font, int guiW, int guiH) {
        blocks.clear();
        List<HudEngine.Block> live = HudEngine.getInstance().blocks(minecraft);
        for (String id : HudLayout.OVERLAY_IDS) {
            if (MediaHudCard.FEATURE_ID.equals(id)) {
                EditBlock card = new EditBlock(id, labelOf(id), Collections.emptyList());
                card.w = MediaHudCard.WIDTH;
                card.h = MediaHudCard.HEIGHT;
                int[] cardPos = HudLayout.pos(id, guiW, guiH, card.w, card.h);
                card.x = cardPos[0];
                card.y = cardPos[1];
                blocks.add(card);
                continue;
            }
            List<HudEngine.Row> rows = null;
            for (HudEngine.Block b : live) {
                if (b.id.equals(id)) { rows = b.rows; break; }
            }
            if (rows == null || rows.isEmpty()) {
                rows = Collections.singletonList(sampleOf(id));
            }
            EditBlock eb = new EditBlock(id, labelOf(id), rows);
            int w = 0;
            int h = HudLayout.PAD * 2;
            for (HudEngine.Row row : rows) {
                w = Math.max(w, rowWidth(font, row));
                h += rowHeight(row);
            }
            eb.w = w + HudLayout.PAD * 2;
            eb.h = h;
            int[] pos = HudLayout.pos(id, guiW, guiH, eb.w, eb.h);
            eb.x = pos[0];
            eb.y = pos[1];
            blocks.add(eb);
        }
    }

    public List<EditBlock> blocks() { return blocks; }

    public boolean mouseDown(double mx, double my) {
        for (int i = blocks.size() - 1; i >= 0; i--) {
            EditBlock b = blocks.get(i);
            if (b.contains(mx, my)) {
                dragging = b;
                dragOffX = (int) Math.round(mx - b.x);
                dragOffY = (int) Math.round(my - b.y);
                return true;
            }
        }
        return false;
    }

    public void mouseMove(double mx, double my) {
        if (dragging == null) return;
        dragging.x = (int) Math.round(mx) - dragOffX;
        dragging.y = (int) Math.round(my) - dragOffY;
    }

    public void mouseUp(int guiW, int guiH) {
        if (dragging == null) return;
        HudLayout.setPos(dragging.id, dragging.x, dragging.y, guiW, guiH, dragging.w, dragging.h);
        int[] pos = HudLayout.pos(dragging.id, guiW, guiH, dragging.w, dragging.h);
        dragging.x = pos[0];
        dragging.y = pos[1];
        dragging = null;
    }

    public boolean resetAt(double mx, double my, Minecraft minecraft, Font font, int guiW, int guiH) {
        for (int i = blocks.size() - 1; i >= 0; i--) {
            EditBlock b = blocks.get(i);
            if (b.contains(mx, my)) {
                HudLayout.resetPos(b.id);
                rebuild(minecraft, font, guiW, guiH);
                return true;
            }
        }
        return false;
    }

    public void resetAll(Minecraft minecraft, Font font, int guiW, int guiH) {
        HudLayout.resetAll();
        rebuild(minecraft, font, guiW, guiH);
    }

    public boolean isDragging() { return dragging != null; }
    public EditBlock dragging() { return dragging; }
}
