package es.spectral.menu.agent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import es.spectral.menu.Compat;

/**
 * Per-tick agent housekeeping, called from the client tick when agent mode is on.
 */
public final class AgentTick {

    private static final int SAMPLE_EVERY_TICKS = 5;

    private static String lastScreen;
    private static boolean lastInWorld;
    private static boolean relayStarted;
    private static int sampleCountdown;

    private AgentTick() {}

    public static void onClientTick(Minecraft minecraft) {
        if (!AgentRuntime.enabled() || minecraft == null) return;
        if (!relayStarted) {
            relayStarted = true;
            AgentRelay.start();
            AgentPolicy.startResolver();
            AgentPolicy.noteServerFromArguments();
        }
        AgentPause.onTick(minecraft);
        AgentInput.tick(minecraft, System.currentTimeMillis());
        if (--sampleCountdown <= 0) {
            sampleCountdown = SAMPLE_EVERY_TICKS;
            AgentStatePublisher.sample(minecraft);
        }

        Screen screen = Compat.getScreen(minecraft);
        String screenName = screen != null ? screen.getClass().getName() : null;
        boolean inWorld = minecraft.level != null;
        if (!equalsNullable(screenName, lastScreen) || inWorld != lastInWorld) {
            AgentInput.releaseAll(minecraft);
            lastScreen = screenName;
            lastInWorld = inWorld;
        }
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
