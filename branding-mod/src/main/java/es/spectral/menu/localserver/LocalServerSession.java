package es.spectral.menu.localserver;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.Compat;

/**
 * Tracks the player's selected Singleplayer host engine ({@code vanilla},
 * {@code beichenmc}, or {@code calcite}) and manages pause-on-Esc and
 * disconnect teardown for an active local Rust server session.
 */
public final class LocalServerSession {

    public static final String ENGINE_VANILLA = "vanilla";
    public static final String ENGINE_BEICHENMC = "beichenmc";
    public static final String ENGINE_CALCITE = "calcite";

    private static final String[] CYCLE_ORDER = { ENGINE_VANILLA, ENGINE_BEICHENMC, ENGINE_CALCITE };
    private static final long CONNECT_CANCEL_GRACE_MS = 1500L;

    private static volatile String selectedEngine = ENGINE_VANILLA;
    private static volatile boolean userOverrodeEngine;

    private static volatile boolean active;
    private static volatile boolean handoffInProgress;
    private static volatile long connectedAtMs;
    private static volatile boolean sawWorldInSession;
    private static volatile String activeBackend;
    private static volatile String activeVersion;
    private static volatile String activeWorldId;
    private static volatile String activeWorldName;
    private static volatile int activePort;
    private static volatile boolean lastSentPaused;

    private LocalServerSession() {}

    public static String selectedEngine() {
        return selectedEngine;
    }

    public static void setSelectedEngine(String engine, boolean byUser) {
        if (engine == null) return;
        String norm = engine.toLowerCase(java.util.Locale.ROOT);
        if (!ENGINE_VANILLA.equals(norm) && !ENGINE_BEICHENMC.equals(norm) && !ENGINE_CALCITE.equals(norm)) {
            return;
        }
        selectedEngine = norm;
        if (byUser) {
            userOverrodeEngine = true;
        }
    }

    public static void applyInitialDefault(String engine) {
        if (!userOverrodeEngine) {
            setSelectedEngine(engine, false);
        }
    }

    public static void resetScreenOverride() {
        userOverrodeEngine = false;
    }

    public static String cycleEngine() {
        String cur = selectedEngine;
        for (int i = 0; i < CYCLE_ORDER.length; i++) {
            if (CYCLE_ORDER[i].equals(cur)) {
                String next = CYCLE_ORDER[(i + 1) % CYCLE_ORDER.length];
                setSelectedEngine(next, true);
                return next;
            }
        }
        setSelectedEngine(ENGINE_VANILLA, true);
        return ENGINE_VANILLA;
    }

    public static boolean isActive() {
        return active;
    }

    public static String activeBackend() {
        return activeBackend;
    }

    public static String activeVersion() {
        return activeVersion;
    }

    public static String activeWorldName() {
        return activeWorldName;
    }

    public static int activePort() {
        return activePort;
    }

    /**
     * Guards the {@code ConnectScreen.startConnecting(...)} handoff: Mojang's
     * {@code startConnecting} synchronously calls {@code mc.disconnect(...)} to
     * clear any prior state before opening the TCP socket. Without this guard,
     * {@link #onDisconnect()} would stop the brand-new local server before the
     * client even connects (causing {@code Connection refused: getsockopt}).
     */
    public static void beginHandoff() {
        handoffInProgress = true;
    }

    public static void endHandoff() {
        handoffInProgress = false;
    }

    public static void markConnected(String backend, String version, String worldId, String worldName, int port) {
        activeBackend = backend;
        activeVersion = version;
        activeWorldId = worldId;
        activeWorldName = worldName;
        activePort = port;
        lastSentPaused = false;
        sawWorldInSession = false;
        connectedAtMs = System.currentTimeMillis();
        active = true;
    }

    /**
     * Driven from {@code MinecraftMixin.espectral$onClientTick}: mirrors Esc
     * pause screens to {@code /tick freeze} and {@code /tick unfreeze} on the
     * local Rust server, and cleans up if the player cancelled or failed out of
     * {@code ConnectScreen} before a level loaded.
     */
    public static void onClientTick(Minecraft minecraft) {
        if (!active || minecraft == null) {
            return;
        }
        if (minecraft.level != null) {
            sawWorldInSession = true;
            Screen screen = Compat.getScreen(minecraft);
            boolean wantPaused = screen != null && screen.isPauseScreen();
            if (wantPaused != lastSentPaused) {
                lastSentPaused = wantPaused;
                LocalServerBridge.setPausedAsync(wantPaused);
            }
            return;
        }

        // No level loaded yet (or already left): if handoff finished and we are
        // back on a non-connecting menu/disconnect screen (e.g. Cancel on
        // ConnectScreen, which swaps directly to parent without mc.disconnect()),
        // stop the local server so it never lingers as an orphan process.
        if (!handoffInProgress && (sawWorldInSession || System.currentTimeMillis() - connectedAtMs >= CONNECT_CANCEL_GRACE_MS)) {
            Screen screen = Compat.getScreen(minecraft);
            if (screen != null && !isTransitionScreen(screen)) {
                onDisconnect();
            }
        }
    }

    private static boolean isTransitionScreen(Screen screen) {
        String name = screen.getClass().getSimpleName();
        return name.contains("Connect")
                || name.contains("Loading")
                || name.contains("Receiving")
                || name.contains("Progress")
                || name.contains("GenericMessage");
    }

    /**
     * Driven from {@code MinecraftMixin.espectral$onDisconnect}: gracefully
     * stops the local server so it flushes chunks and syncs {@code Data.Player}
     * back to {@code level.dat}.
     */
    public static void onDisconnect() {
        if (!active || handoffInProgress) {
            return;
        }
        active = false;
        sawWorldInSession = false;
        lastSentPaused = false;
        activeBackend = null;
        activeVersion = null;
        activeWorldId = null;
        activeWorldName = null;
        activePort = 0;
        LocalServerBridge.stopAsync();
    }
}
