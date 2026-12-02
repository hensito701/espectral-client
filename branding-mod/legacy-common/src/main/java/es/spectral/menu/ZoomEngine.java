package es.spectral.menu;

import net.minecraft.client.Minecraft;

/** Native hold-to-zoom (Java 8 port). */
public final class ZoomEngine {

    public static final float TARGET_SCALE = 0.25f;
    private static final float EASE_SPEED = 14.0f;
    private static final float EPSILON = 0.001f;

    private static final ZoomEngine INSTANCE = new ZoomEngine();
    public static ZoomEngine getInstance() { return INSTANCE; }
    private ZoomEngine() {}

    private volatile boolean engaged;
    private float scale = 1.0f;
    private long lastFrameNanos;
    private boolean smoothCameraBackup;
    private boolean smoothCameraOwned;

    public void onTick(Minecraft minecraft) {
        engaged = isEngaged(minecraft);
        if (engaged && !smoothCameraOwned) {
            smoothCameraBackup = minecraft.options.smoothCamera;
            minecraft.options.smoothCamera = true;
            smoothCameraOwned = true;
        } else if (!engaged && smoothCameraOwned) {
            minecraft.options.smoothCamera = smoothCameraBackup;
            smoothCameraOwned = false;
        }
    }

    public float fovScale() {
        long now = System.nanoTime();
        float dt = lastFrameNanos == 0L ? 0.0f : Math.min((now - lastFrameNanos) / 1.0e9f, 0.1f);
        lastFrameNanos = now;

        float target = engaged ? TARGET_SCALE : 1.0f;
        if (Math.abs(target - scale) <= EPSILON) {
            scale = target;
        } else if (dt > 0.0f) {
            scale += (target - scale) * (1.0f - (float) Math.exp(-EASE_SPEED * dt));
        }
        return scale;
    }

    private static boolean isEngaged(Minecraft minecraft) {
        return minecraft != null
                && minecraft.player != null
                && !Compat.isScreenOpen(minecraft)
                && ClientConfig.getInstance().isFeatureEnabled("zoom")
                && EspectralClient.ZOOM_KEY != null
                && EspectralClient.ZOOM_KEY.isDown();
    }
}
