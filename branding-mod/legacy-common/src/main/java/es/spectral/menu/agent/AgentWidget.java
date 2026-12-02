package es.spectral.menu.agent;

/** One clickable region exposed to the agent screen_tree tool (Java 8 port). */
public final class AgentWidget {
    private final String id;
    private final String type;
    private final String text;
    private final int x, y, w, h;

    public AgentWidget(String id, String type, String text, int x, int y, int w, int h) {
        this.id = id; this.type = type; this.text = text;
        this.x = x; this.y = y; this.w = w; this.h = h;
    }

    public String id() { return id; }
    public String type() { return type; }
    public String text() { return text; }
    public int x() { return x; }
    public int y() { return y; }
    public int w() { return w; }
    public int h() { return h; }
}
