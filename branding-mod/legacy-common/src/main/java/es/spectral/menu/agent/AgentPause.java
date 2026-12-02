package es.spectral.menu.agent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import es.spectral.menu.EspectralClient;

/**
 * F8 pause: the human's kill switch for agent input.
 */
public final class AgentPause {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");

    private static volatile boolean paused;
    private static boolean lastDown;
    private static volatile long lastToggleAt;

    private AgentPause() {}

    public static boolean paused() {
        return paused;
    }

    public static void onTick(Minecraft minecraft) {
        KeyMapping key = EspectralClient.AGENT_PAUSE_KEY;
        if (key == null) return;
        boolean down;
        try {
            down = key.isDown();
        } catch (Throwable t) {
            return;
        }
        if (down && !lastDown) {
            paused = !paused;
            lastToggleAt = System.currentTimeMillis();
            LOGGER.info("agent: {}", paused ? "PAUSED (F8)" : "ACTIVE (F8)");
        }
        lastDown = down;
    }

    public static long lastToggleAt() {
        return lastToggleAt;
    }

    public static String indicator() {
        return paused ? "AGENT PAUSED (F8)" : null;
    }
}
