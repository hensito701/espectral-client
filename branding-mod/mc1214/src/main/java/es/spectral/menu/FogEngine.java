package es.spectral.menu;

/** Native no-fog (1.21-1.21.5). */
public final class FogEngine {

    public static final float FAR = 1024.0f;

    private FogEngine() {}

    public static boolean isEnabled() {
        return ClientConfig.getInstance().isFeatureEnabled("nofog");
    }
}
