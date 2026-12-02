package es.spectral.menu;

/** Native no-fog (1.15.2 / 1.16.5). */
public final class FogEngine {
    public static final float FAR = 1024.0f;
    private FogEngine() {}
    public static boolean isEnabled() {
        return ClientConfig.getInstance().isFeatureEnabled("nofog");
    }
}
