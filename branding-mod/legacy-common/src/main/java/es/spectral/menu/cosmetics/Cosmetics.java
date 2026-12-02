package es.spectral.menu.cosmetics;

import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;

/** Public cosmetics/badge API (Java 8 port for 1.15.2 / 1.16.5). */
public final class Cosmetics {

    public static final String FEATURE_COSMETICS = "cosmetics";
    public static final String FEATURE_BADGES = "badges";

    private Cosmetics() {}

    public static Loadout loadoutFor(UUID uuid) {
        if (uuid == null || !feature(FEATURE_COSMETICS)) return null;
        ClientConfig.CosmeticsState state = ClientConfig.getInstance().cosmeticsState();
        if (isSelf(uuid)) {
            if (!state.own) return null;
            CosmeticsService.Own own = CosmeticsService.own();
            if (!ownMatches(uuid, own)) return null;
            return own.grant() != null ? ownSlots(own.loadout(), state) : null;
        }
        if (!state.others) return null;
        GrantVerifier.Grant grant = CosmeticsService.peerGrant(uuid);
        if (grant == null) return null;
        Loadout loadout = CosmeticsService.peerLoadout(uuid);
        return loadout != null && !loadout.isEmpty() ? loadout : null;
    }

    private static volatile Loadout lastOwnSource;
    private static volatile int lastOwnMask = -1;
    private static volatile Loadout lastOwnFiltered;

    private static Loadout ownSlots(Loadout loadout, ClientConfig.CosmeticsState state) {
        if (loadout == null) return null;
        if (state.slotMask == ClientConfig.CosmeticsState.ALL_SLOTS) return loadout;
        if (loadout == lastOwnSource && state.slotMask == lastOwnMask) return lastOwnFiltered;
        Loadout filtered = new Loadout(
                state.slotVisible("espalda") ? loadout.espalda() : null,
                state.slotVisible("cuello") ? loadout.cuello() : null,
                state.slotVisible("cabeza") ? loadout.cabeza() : null,
                state.slotVisible("elitros") ? loadout.elitros() : null);
        Loadout result = filtered.isEmpty() ? null : filtered;
        lastOwnSource = loadout;
        lastOwnMask = state.slotMask;
        lastOwnFiltered = result;
        return result;
    }

    public static boolean hasBadge(UUID uuid) {
        if (uuid == null || !feature(FEATURE_BADGES)) return false;
        if (isSelf(uuid)) {
            CosmeticsService.Own own = CosmeticsService.own();
            return ownMatches(uuid, own) && own.share();
        }
        return CosmeticsService.peerPresent(uuid);
    }

    public static boolean isSupporter(UUID uuid) {
        if (!hasBadge(uuid)) return false;
        GrantVerifier.Grant grant = isSelf(uuid)
                ? CosmeticsService.own().grant()
                : CosmeticsService.peerGrant(uuid);
        return grant != null && grant.hasFlag("supporter");
    }

    public static boolean ownMvp() {
        Minecraft minecraft = Minecraft.getInstance();
        CosmeticsService.Own own = CosmeticsService.own();
        return minecraft != null && minecraft.player != null
                && ownMatches(minecraft.player.getUUID(), own)
                && own.grant() != null && own.grant().hasFlag("mvp");
    }

    public static boolean emotesEnabled() {
        return feature(FEATURE_COSMETICS)
                && ClientConfig.getInstance().cosmeticsState().emotes
                && CosmeticsService.own().emotes();
    }

    public static boolean reducedMotion() {
        return ClientConfig.getInstance().reducedMotion();
    }

    public static boolean physicsEnabled() {
        return ClientConfig.getInstance().cosmeticsState().physics && !reducedMotion();
    }

    public static void onClientTick(Minecraft minecraft) {
        CosmeticsService.onClientTick(minecraft);
    }

    public static Component decorateNameTag(Component base, UUID uuid) {
        if (base == null || uuid == null || !feature(FEATURE_BADGES)) return base;
        if (!hasBadge(uuid)) return base;
        return Compat.append(Compat.badgePrefix(isSupporter(uuid)), base);
    }

    public static Component suiteLabel(String translationKey) {
        return Compat.suiteLabel(translationKey);
    }

    private static boolean feature(String id) {
        return ClientConfig.getInstance().isFeatureEnabled(id);
    }

    private static boolean isSelf(UUID uuid) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.player != null
                && uuid.equals(minecraft.player.getUUID());
    }

    private static boolean ownMatches(UUID uuid, CosmeticsService.Own own) {
        return own.uuid() != null && own.uuid().equals(uuid);
    }

    public static Component decorateEntityNameTag(Component base, Object entity) {
        if (entity instanceof Player) {
            return decorateNameTag(base, ((Player) entity).getUUID());
        }
        return base;
    }
}
