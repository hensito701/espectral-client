package es.spectral.menu.agent;

import net.minecraft.client.Minecraft;

/**
 * Publishes the current {@link AgentState} from the client tick.
 */
public final class AgentStatePublisher {

    private static volatile AgentState latest;

    private AgentStatePublisher() {}

    public static void sample(Minecraft minecraft) {
        try {
            latest = AgentStates.snapshot(minecraft);
        } catch (Throwable ignored) {
        }
    }

    public static AgentState current() {
        return latest;
    }
}
