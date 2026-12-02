package es.spectral.menu.cosmetics.render;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.Compat;
import es.spectral.menu.cosmetics.Catalog;
import es.spectral.menu.cosmetics.Cosmetics;
import es.spectral.menu.cosmetics.Loadout;

/** Per-wearer cosmetic motion state (Java 8 port for 1.15.2 / 1.16.5). */
public final class WearerSims {

    public static final String PREVIEW_PROPERTY = "espectral.cosmetics.preview";
    public static final int MAX_SIMULATED = 8;
    public static final float SIM_RANGE = 24.0f;

    private static final String[] NO_IDS = new String[0];
    private static final MotionDriver.State[][] NO_STATES = new MotionDriver.State[0][];

    private static final Map<UUID, Entry> ENTRIES = new HashMap<>();
    private static final List<Entry> SORTED = new ArrayList<>();

    private static Loadout previewLoadout;
    private static boolean previewResolved;

    private WearerSims() {}

    public static Loadout loadoutFor(UUID uuid) {
        if (!ClientConfig.getInstance().isFeatureEnabled(Cosmetics.FEATURE_COSMETICS)) return null;
        if (previewActive() && isSelf(uuid)) {
            Loadout preview = previewLoadout();
            return preview != null ? preview : Cosmetics.loadoutFor(uuid);
        }
        return Cosmetics.loadoutFor(uuid);
    }

    public static boolean previewActive() {
        String p = System.getProperty(PREVIEW_PROPERTY);
        return FabricLoader.getInstance().isDevelopmentEnvironment() && p != null && !p.trim().isEmpty();
    }

    private static boolean isSelf(UUID uuid) {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null && uuid.equals(mc.player.getUUID());
    }

    public static Loadout previewLoadout() {
        if (previewResolved) return previewLoadout;
        previewResolved = true;
        String prop = System.getProperty(PREVIEW_PROPERTY);
        if (prop == null || prop.trim().isEmpty()) return null;
        Map<String, String> bySlot = new LinkedHashMap<>(5);
        for (String raw : prop.split(",")) {
            String id = raw.trim().toLowerCase(Locale.ROOT);
            if (id.isEmpty()) continue;
            Catalog.Item item = Catalog.get().item(id);
            if (item == null) continue;
            bySlot.putIfAbsent(item.slot(), id);
        }
        Set<String> allFlags = new HashSet<>(Arrays.asList("supporter", "mvp"));
        previewLoadout = Catalog.get().filter(Catalog.get().fromMap(bySlot), allFlags);
        return previewLoadout;
    }

    public static Entry entryFor(UUID uuid, Loadout loadout) {
        Entry e = ENTRIES.get(uuid);
        if (e == null) {
            e = new Entry(uuid);
            ENTRIES.put(uuid, e);
        }
        e.setLoadout(loadout);
        return e;
    }

    public static void clear() { ENTRIES.clear(); }

    public static Entry lookup(UUID uuid) {
        return uuid == null ? null : ENTRIES.get(uuid);
    }

    public static void tick(Minecraft mc) {
        ItemModels.tick(mc);
        if (previewActive() && !previewResolved) previewLoadout();
        if (mc == null || mc.level == null || mc.player == null) {
            if (!ENTRIES.isEmpty()) ENTRIES.clear();
            return;
        }
        List<AbstractClientPlayer> players = mc.level.players();
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();

        SORTED.clear();
        for (AbstractClientPlayer p : players) {
            Loadout loadout = loadoutFor(p.getUUID());
            if (loadout == null) {
                ENTRIES.remove(p.getUUID());
                continue;
            }
            Entry e = entryFor(p.getUUID(), loadout);
            e.updateMotion(p);
            double dx = p.getX() - px, dy = p.getY() - py, dz = p.getZ() - pz;
            e.distSq = dx * dx + dy * dy + dz * dz;
            e.simulated = false;
            SORTED.add(e);
        }
        SORTED.sort((a, b) -> Double.compare(a.distSq, b.distSq));
        int simulated = 0;
        for (Entry e : SORTED) {
            if (e.distSq > (double) SIM_RANGE * SIM_RANGE) break;
            if (simulated >= MAX_SIMULATED) break;
            e.simulated = true;
            simulated++;
        }

        boolean physics = Cosmetics.physicsEnabled();
        for (Entry e : SORTED) {
            if (!e.simulated || !physics) e.restMotion();
            else e.stepMotion();
        }

        if (ENTRIES.size() > SORTED.size()) {
            Iterator<Map.Entry<UUID, Entry>> it = ENTRIES.entrySet().iterator();
            while (it.hasNext()) {
                if (!containsEntry(SORTED, it.next().getValue())) it.remove();
            }
        }
    }

    private static boolean containsEntry(List<Entry> list, Entry e) {
        for (int i = 0; i < list.size(); i++) if (list.get(i) == e) return true;
        return false;
    }

    private static final class StateSet {
        final String[] ids;
        final MotionDriver.State[][] states;
        StateSet(String[] ids, MotionDriver.State[][] states) { this.ids = ids; this.states = states; }
    }

    public static final class Entry {
        final UUID uuid;
        public Loadout loadout;
        final MotionDriver.Input input = new MotionDriver.Input();
        private volatile StateSet motion = new StateSet(NO_IDS, NO_STATES);
        float prevBodyRot, prevHeadRot;
        float vySmooth;
        boolean hasPrev;
        boolean simulated;
        double distSq;

        Entry(UUID uuid) { this.uuid = uuid; }

        void setLoadout(Loadout loadout) {
            if (loadout == this.loadout || loadout.equals(this.loadout)) return;
            this.loadout = loadout;
            this.motion = buildState(loadout);
        }

        public MotionDriver.State[] statesFor(String itemId) {
            if (itemId == null) return null;
            StateSet set = motion;
            for (int i = 0; i < set.ids.length; i++) {
                if (itemId.equals(set.ids[i])) return set.states[i];
            }
            return null;
        }

        void updateMotion(Player p) {
            float bodyRot = p.yBodyRot;
            float headRot = p.yHeadRot;
            float yawDelta = 0f, headYawDelta = 0f;
            if (hasPrev) {
                yawDelta = Mth.wrapDegrees(bodyRot - prevBodyRot);
                headYawDelta = Mth.wrapDegrees(headRot - prevHeadRot);
            } else {
                hasPrev = true;
            }
            prevBodyRot = bodyRot;
            prevHeadRot = headRot;

            float vy = (float) p.getDeltaMovement().y;
            boolean landing = vySmooth < -0.22f && vy > -0.05f;
            vySmooth += (vy - vySmooth) * 0.5f;

            boolean gliding = p.isFallFlying();
            boolean swimming = p.getPose() == Pose.SWIMMING;

            float yaw = (float) Math.toRadians(bodyRot);
            float forward = (float) (-p.getDeltaMovement().x * Math.sin(yaw)
                    + p.getDeltaMovement().z * Math.cos(yaw));

            input.sneak = p.isCrouching();
            input.sprint = p.isSprinting();
            input.glide = gliding;
            input.swim = swimming;
            input.airborne = !Compat.isOnGround(p);
            input.speed = forward;
            input.fallSpeed = Math.max(0f, -vy);
            input.yawDelta = yawDelta;
            input.headYawDelta = headYawDelta;
            input.landing = landing;
            input.ageInTicks = p.tickCount;
        }

        void stepMotion() {
            StateSet set = motion;
            for (int i = 0; i < set.ids.length; i++) {
                String id = set.ids[i];
                MotionDriver.State[] states = set.states[i];
                if (ItemModels.specCount(id) != states.length) {
                    states = newArray(id);
                    set.states[i] = states;
                }
                ItemModels.step(id, states, input);
            }
        }

        void restMotion() {
            StateSet set = motion;
            for (int i = 0; i < set.ids.length; i++) {
                ItemModels.rest(set.ids[i], set.states[i]);
            }
        }

        private static StateSet buildState(Loadout loadout) {
            if (loadout == null || loadout.isEmpty()) return new StateSet(NO_IDS, NO_STATES);
            String[] slots = {"espalda", "cuello", "cabeza"};
            List<String> ids = new ArrayList<>(slots.length);
            List<MotionDriver.State[]> states = new ArrayList<>(slots.length);
            for (String slot : slots) {
                String id = loadout.forSlot(slot);
                if (id == null || ItemModels.specCount(id) <= 0) continue;
                ids.add(id);
                states.add(newArray(id));
            }
            return new StateSet(ids.toArray(new String[0]), states.toArray(new MotionDriver.State[0][]));
        }

        private static MotionDriver.State[] newArray(String id) {
            MotionDriver.State[] array = new MotionDriver.State[ItemModels.specCount(id)];
            for (int i = 0; i < array.length; i++) array[i] = new MotionDriver.State();
            ItemModels.rest(id, array);
            return array;
        }
    }
}
