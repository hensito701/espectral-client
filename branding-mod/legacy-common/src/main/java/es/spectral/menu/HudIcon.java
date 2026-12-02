package es.spectral.menu;

import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.item.ItemStack;

/** Version-agnostic icon attached to a HUD overlay row (MC 1.15.2 / 1.16.5). */
public final class HudIcon {

    public enum Kind { HEART, ITEM, EFFECT }
    public enum Heart { NORMAL, POISIONED, WITHERED, ABSORBING }

    public final Kind kind;
    public final Heart heart;
    public final ItemStack item;
    public final MobEffect effect;

    private HudIcon(Kind kind, Heart heart, ItemStack item, MobEffect effect) {
        this.kind = kind;
        this.heart = heart;
        this.item = item;
        this.effect = effect;
    }

    public static HudIcon heart(Heart heart) {
        return new HudIcon(Kind.HEART, heart, null, null);
    }

    public static HudIcon item(ItemStack stack) {
        return new HudIcon(Kind.ITEM, null, stack, null);
    }

    public static HudIcon effect(MobEffect effect) {
        return new HudIcon(Kind.EFFECT, null, null, effect);
    }

    public int size() {
        switch (kind) {
            case ITEM: return 16;
            case EFFECT: return 18;
            case HEART:
            default: return 9;
        }
    }
}
