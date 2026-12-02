package es.spectral.menu.agent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;

import es.spectral.menu.Compat;

/**
 * Samples the client into an {@link AgentState} on the render thread.
 */
public final class AgentStates {

    private AgentStates() {}

    public static AgentState snapshot(Minecraft minecraft) {
        if (minecraft == null) {
            return new AgentState(AgentState.LOADING, null, null, null,
                    AgentPolicy.Context.MENU, false, false);
        }
        Screen screen = Compat.getScreen(minecraft);
        String screenClass = screen != null ? screen.getClass().getName() : null;
        boolean inWorld = minecraft.level != null && minecraft.player != null;
        String phase = inWorld ? AgentState.IN_WORLD
                : (screen != null ? AgentState.TITLE : AgentState.LOADING);
        ServerData serverData = minecraft.getCurrentServer();
        String server = serverData != null ? serverData.ip : null;
        String world = Compat.singleplayerWorldName(minecraft);
        AgentPolicy.Context ctx = AgentPolicy.classify(minecraft);
        return new AgentState(phase, screenClass, server, world, ctx, AgentPause.paused(), false);
    }
}
