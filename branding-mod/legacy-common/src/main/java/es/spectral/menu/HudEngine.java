package es.spectral.menu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

/** Text HUD overlays (potionstatus, coords, healthstatus, armorstatus, fpsping) — Java 8 port. */
public final class HudEngine {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final HudEngine INSTANCE = new HudEngine();

    public static HudEngine getInstance() { return INSTANCE; }
    private HudEngine() {}

    private boolean lastLowFire;
    private boolean lastClearWater;
    private boolean lastFullbright;
    private boolean lastNoFog;

    public static boolean isEnabled(String id) {
        return ClientConfig.getInstance().isFeatureEnabled(id);
    }

    public void onTick(Minecraft minecraft) {
        if (minecraft == null) return;
        boolean lowFire = isEnabled("lowfire");
        if (lowFire != lastLowFire) {
            lastLowFire = lowFire;
            LOGGER.info("LowFire {}", lowFire ? "on: fire overlay lowered" : "off: vanilla fire overlay restored");
        }
        boolean clearWater = isEnabled("clearwater");
        if (clearWater != lastClearWater) {
            lastClearWater = clearWater;
            LOGGER.info("ClearWater {}", clearWater ? "on: underwater overlay + water fog cleared"
                    : "off: vanilla water rendering restored");
        }
        boolean fullbright = FullbrightEngine.isEnabled();
        if (fullbright != lastFullbright) {
            lastFullbright = fullbright;
            LOGGER.info("Fullbright {}", fullbright ? "on: lightmap at full night vision" : "off: vanilla lightmap");
        }
        boolean noFog = FogEngine.isEnabled();
        if (noFog != lastNoFog) {
            lastNoFog = noFog;
            LOGGER.info("NoFog {}", noFog ? "on: atmospheric fog pushed past view distance" : "off: vanilla fog");
        }
    }

    public static final class Row {
        public final String text;
        public final HudIcon icon;
        public Row(String text, HudIcon icon) { this.text = text; this.icon = icon; }
    }

    public static final class Block {
        public final String id;
        public final List<Row> rows;
        public Block(String id, List<Row> rows) { this.id = id; this.rows = rows; }
    }

    public List<Block> blocks(Minecraft minecraft) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return Collections.emptyList();
        }
        List<Block> out = new ArrayList<>(5);
        if (isEnabled("fpsping")) {
            out.add(new Block("fpsping", Collections.singletonList(new Row(fpsPingLine(minecraft), null))));
        }
        if (isEnabled("coords")) {
            out.add(new Block("coords", Collections.singletonList(new Row(
                    trOr("espectral.hud.coords", "XYZ: %s / %s / %s [%s]",
                            fmt(minecraft.player.getX()), fmt(minecraft.player.getY()), fmt(minecraft.player.getZ()),
                            facingName(minecraft)), null))));
        }
        if (isEnabled("healthstatus")) {
            float health = minecraft.player.getHealth();
            float max = minecraft.player.getMaxHealth();
            float absorption = minecraft.player.getAbsorptionAmount();
            String line = absorption > 0.05f
                    ? trOr("espectral.hud.health.absorption", "Health: %s/%s (+%s)",
                            fmt(health), fmt(max), fmt(absorption))
                    : trOr("espectral.hud.health", "Health: %s/%s", fmt(health), fmt(max));
            out.add(new Block("healthstatus", Collections.singletonList(new Row(line, HudIcon.heart(heartFor(minecraft))))));
        }
        if (isEnabled("armorstatus")) {
            List<Row> armor = armorRows(minecraft);
            if (!armor.isEmpty()) out.add(new Block("armorstatus", armor));
        }
        if (isEnabled("potionstatus")) {
            List<Row> potions = potionRows(minecraft);
            if (!potions.isEmpty()) out.add(new Block("potionstatus", potions));
        }
        return out;
    }

    private static HudIcon.Heart heartFor(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player.hasEffect(MobEffects.POISON)) return HudIcon.Heart.POISONED;
        if (player.hasEffect(MobEffects.WITHER)) return HudIcon.Heart.WITHERED;
        if (player.getAbsorptionAmount() > 0.05f) return HudIcon.Heart.ABSORBING;
        return HudIcon.Heart.NORMAL;
    }

    private static List<Row> potionRows(Minecraft minecraft) {
        List<Row> rows = new ArrayList<>();
        for (MobEffectInstance instance : minecraft.player.getActiveEffects()) {
            String name = instance.getEffect().getDisplayName().getString();
            String level = toRoman(instance.getAmplifier() + 1);
            rows.add(new Row(name + " " + level + " " + formatDuration(instance),
                    HudIcon.effect(instance.getEffect())));
        }
        return rows;
    }

    private static String fpsPingLine(Minecraft minecraft) {
        String line = trOr("espectral.hud.fps", "FPS: %s", Compat.fps());
        if (minecraft.getConnection() != null && minecraft.player != null) {
            PlayerInfo info = minecraft.getConnection().getPlayerInfo(minecraft.player.getUUID());
            if (info != null) {
                line += " | " + trOr("espectral.hud.ping", "Ping: %s ms", info.getLatency());
            }
        }
        return line;
    }

    private static String facingName(Minecraft minecraft) {
        String raw = minecraft.player.getDirection().getName();
        switch (raw) {
            case "north": return trOr("espectral.hud.facing.north", "North");
            case "south": return trOr("espectral.hud.facing.south", "South");
            case "west": return trOr("espectral.hud.facing.west", "West");
            case "east": return trOr("espectral.hud.facing.east", "East");
            case "up": return trOr("espectral.hud.facing.up", "Up");
            case "down": return trOr("espectral.hud.facing.down", "Down");
            default: return raw;
        }
    }

    private static List<Row> armorRows(Minecraft minecraft) {
        List<Row> rows = new ArrayList<>(4);
        addArmorPiece(rows, minecraft, EquipmentSlot.HEAD, trOr("espectral.hud.armor.head", "Helmet"));
        addArmorPiece(rows, minecraft, EquipmentSlot.CHEST, trOr("espectral.hud.armor.chest", "Chestplate"));
        addArmorPiece(rows, minecraft, EquipmentSlot.LEGS, trOr("espectral.hud.armor.legs", "Leggings"));
        addArmorPiece(rows, minecraft, EquipmentSlot.FEET, trOr("espectral.hud.armor.feet", "Boots"));
        return rows;
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String trOr(String key, String fallback, Object... args) {
        if (I18n.exists(key)) {
            return I18n.get(key, args);
        }
        return args == null || args.length == 0 ? fallback : String.format(Locale.ROOT, fallback, args);
    }

    private static void addArmorPiece(List<Row> rows, Minecraft minecraft, EquipmentSlot slot, String label) {
        ItemStack stack = minecraft.player.getItemBySlot(slot);
        if (stack == null || stack.isEmpty()) return;
        HudIcon icon = HudIcon.item(stack);
        if (!stack.isDamageableItem()) {
            rows.add(new Row(label + ": --", icon));
            return;
        }
        int max = stack.getMaxDamage();
        int remaining = Math.max(0, max - stack.getDamageValue());
        rows.add(new Row(label + ": " + remaining + "/" + max, icon));
    }

    private static String formatDuration(MobEffectInstance instance) {
        int ticks = Math.max(0, instance.getDuration());
        int totalSec = ticks / 20;
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format(Locale.ROOT, "%d:%02d", min, sec);
    }

    private static String toRoman(int n) {
        switch (n) {
            case 1: return "I";
            case 2: return "II";
            case 3: return "III";
            case 4: return "IV";
            case 5: return "V";
            default: return Integer.toString(n);
        }
    }
}
