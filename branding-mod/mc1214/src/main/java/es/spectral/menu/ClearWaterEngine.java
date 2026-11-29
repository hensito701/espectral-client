package es.spectral.menu;

/** Clear-water rendering (1.21-1.21.5). */
public final class ClearWaterEngine {

    private static final ClearWaterEngine INSTANCE = new ClearWaterEngine();

    public static ClearWaterEngine getInstance() {
        return INSTANCE;
    }

    private ClearWaterEngine() {}

    public static final float WATER_FOG_START = 64.0f;
    public static final float WATER_FOG_END = 1024.0f;

    public boolean isEnabled() {
        return ClientConfig.getInstance().isFeatureEnabled("clearwater");
    }
}
