package es.spectral.menu.agent;

import com.google.gson.JsonObject;

/** Immutable state report for the agent relay (Java 8 port). */
public final class AgentState {

    public static final String LOADING = "loading";
    public static final String TITLE = "title";
    public static final String JOINING = "joining";
    public static final String IN_WORLD = "in_world";
    public static final String DISCONNECTED = "disconnected";

    private final String phase;
    private final String screen;
    private final String server;
    private final String world;
    private final AgentPolicy.Context context;
    private final boolean paused;
    private final boolean recording;

    public AgentState(String phase, String screen, String server, String world,
            AgentPolicy.Context context, boolean paused, boolean recording) {
        this.phase = phase;
        this.screen = screen;
        this.server = server;
        this.world = world;
        this.context = context;
        this.paused = paused;
        this.recording = recording;
    }

    public String phase() { return phase; }
    public String screen() { return screen; }
    public String server() { return server; }
    public String world() { return world; }
    public AgentPolicy.Context context() { return context; }
    public boolean paused() { return paused; }
    public boolean recording() { return recording; }

    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("phase", phase);
        if (screen != null) json.addProperty("screen", screen);
        if (server != null) json.addProperty("server", server);
        if (world != null) json.addProperty("world", world);
        json.addProperty("context", context != null ? context.wireName() : AgentPolicy.Context.MENU.wireName());
        json.addProperty("paused", paused);
        json.addProperty("recording", recording);
        return json;
    }

    public boolean sameAs(AgentState other) {
        if (other == null) return false;
        return eq(phase, other.phase) && eq(screen, other.screen) && eq(server, other.server)
                && eq(world, other.world) && context == other.context
                && paused == other.paused && recording == other.recording;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
