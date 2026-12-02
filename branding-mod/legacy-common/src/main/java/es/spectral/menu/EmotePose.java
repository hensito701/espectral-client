package es.spectral.menu;

/** Minecraft-free pose math for the five local emotes (Java 8 port). */
public final class EmotePose {

    public static final String WAVE = "saludo";
    public static final String BOW = "reverencia";
    public static final String CLAP = "aplauso";
    public static final String SIT = "sentarse";
    public static final String INVOCATION = "invocacion";

    public static final int BODY = 0;
    public static final int HEAD = 1;
    public static final int RIGHT_ARM = 2;
    public static final int LEFT_ARM = 3;
    public static final int RIGHT_LEG = 4;
    public static final int LEFT_LEG = 5;
    public static final int ROOT = 6;
    public static final int PARTS = 7;
    public static final int STRIDE = 6;
    public static final int X = 0;
    public static final int Y = 1;
    public static final int Z = 2;
    public static final int X_ROT = 3;
    public static final int Y_ROT = 4;
    public static final int Z_ROT = 5;

    public static final float SHOULDER_X = 5.0f;
    public static final float SHOULDER_Y = 2.0f;
    public static final float HIP_Y = 12.0f;
    public static final float HEAD_MIN_X = -4.0f;
    public static final float HEAD_MIN_Y = -8.0f;
    public static final float HEAD_MIN_Z = -4.0f;
    public static final float HEAD_MAX_X = 4.0f;
    public static final float HEAD_MAX_Y = 0.0f;
    public static final float HEAD_MAX_Z = 4.0f;
    public static final float GROUND_Y = 24.0f;

    public static final float WAVE_SECONDS = 1.8f;
    public static final float BOW_SECONDS = 2.4f;
    public static final float CLAP_SECONDS = 3.2f;
    public static final float BLEND_SECONDS = 0.25f;

    public static final float WAVE_ZROT = 2.44f;
    public static final float WAVE_SWAY = 0.25f;
    public static final float WAVE_SWAY_RATE = 7.0f;
    public static final float WAVE_XROT = -0.30f;
    public static final float WAVE_SHOULDER_OUT = 1.5f;
    public static final float WAVE_SHOULDER_UP = 0.9f;
    public static final float WAVE_HEAD_YROT = 0.10f;
    public static final float WAVE_HEAD_ZROT = -0.04f;
    public static final float WAVE_HEAD_XROT = -0.10f;

    public static final float CLAP_XROT = -1.42f;
    public static final float CLAP_CONTACT = 0.4979f;
    public static final float CLAP_OPEN = 0.17f;
    public static final float CLAP_HZ = 3.0f;
    public static final float CLAP_SHOULDER_FWD = 1.2f;
    public static final float CLAP_SHOULDER_OUT = 0.6f;

    public static final float BOW_PITCH = 0.55f;
    public static final float BOW_NOD = 0.10f;
    public static final float BOW_ARM = -0.10f;
    public static final float BOW_ARM_OUT = 0.6f;

    public static final float SIT_DROP = 11.0f;
    public static final float SIT_LEG = -1.50f;
    public static final float SIT_SPREAD = 0.14f;
    public static final float SIT_ARM = -1.05f;
    public static final float SIT_ARM_OUT = 0.6f;

    public static final float INVOCATION_XROT = -2.60f;
    public static final float INVOCATION_ZROT = 0.50f;
    public static final float INVOCATION_HEAD = -0.25f;
    public static final float INVOCATION_BODY = -0.05f;
    public static final float INVOCATION_BOB = 0.5f;
    public static final float INVOCATION_SHOULDER_OUT = 1.2f;
    public static final float INVOCATION_SHOULDER_UP = 0.4f;

    private EmotePose() {}

    public static float duration(String id) {
        if (WAVE.equals(id)) return WAVE_SECONDS;
        if (BOW.equals(id)) return BOW_SECONDS;
        if (CLAP.equals(id)) return CLAP_SECONDS;
        return -1.0f;
    }

    public static boolean additiveRotation(int part) {
        return part == HEAD || part == BODY;
    }

    public static boolean loops(String id) {
        return SIT.equals(id) || INVOCATION.equals(id);
    }

    public static boolean write(String id, float t, boolean reducedMotion, float[] out) {
        java.util.Arrays.fill(out, 0, PARTS * STRIDE, 0.0f);
        if (WAVE.equals(id)) { wave(t, reducedMotion, out); return true; }
        if (BOW.equals(id)) { bow(t, reducedMotion, out); return true; }
        if (CLAP.equals(id)) { clap(t, reducedMotion, out); return true; }
        if (SIT.equals(id)) { sit(t, reducedMotion, out); return true; }
        if (INVOCATION.equals(id)) { invocation(t, reducedMotion, out); return true; }
        return false;
    }

    public static float blendWeight(String id, float t) {
        float w = smoothstep(t / BLEND_SECONDS);
        float d = duration(id);
        if (d > 0.0f) w = Math.min(w, smoothstep((d - t) / BLEND_SECONDS));
        return clamp01(w);
    }

    private static void wave(float t, boolean reducedMotion, float[] out) {
        float env = envelope(t, 0.30f, 0.35f, WAVE_SECONDS);
        float lead = clamp01(Math.min(smoothstep(t / 0.10f), smoothstep((WAVE_SECONDS - t) / 0.14f)));
        float sway = reducedMotion ? 0.0f : (float) Math.sin(t * WAVE_SWAY_RATE) * WAVE_SWAY;
        float up = env * (WAVE_ZROT + sway);
        set(out, RIGHT_ARM, -WAVE_SHOULDER_OUT * lead, WAVE_SHOULDER_UP * lead, 0.0f,
                WAVE_XROT * env, 0.0f, up);
        set(out, HEAD, 0.0f, 0.0f, 0.0f, WAVE_HEAD_XROT * env, WAVE_HEAD_YROT * env, WAVE_HEAD_ZROT * env);
        set(out, BODY, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -0.03f * env);
    }

    private static void clap(float t, boolean reducedMotion, float[] out) {
        float env = envelope(t, 0.25f, 0.25f, CLAP_SECONDS);
        float open = reducedMotion ? 0.65f : 0.5f - 0.5f * (float) Math.cos(t * CLAP_HZ * 2.0 * Math.PI);
        float inward = (CLAP_CONTACT - CLAP_OPEN * open) * env;
        set(out, RIGHT_ARM, -CLAP_SHOULDER_OUT * env, 0.0f, -CLAP_SHOULDER_FWD * env, CLAP_XROT * env, -inward, 0.0f);
        set(out, LEFT_ARM, CLAP_SHOULDER_OUT * env, 0.0f, -CLAP_SHOULDER_FWD * env, CLAP_XROT * env, inward, 0.0f);
        float beat = reducedMotion ? 0.0f : (1.0f - open) * 0.03f * env;
        set(out, BODY, 0.0f, 0.0f, 0.0f, beat, 0.0f, 0.0f);
        set(out, HEAD, 0.0f, 0.0f, 0.0f, -0.06f * env - beat * 0.5f, 0.0f, 0.0f);
    }

    private static void bow(float t, boolean reducedMotion, float[] out) {
        float env = envelope(t, 0.50f, 0.60f, BOW_SECONDS);
        float a = BOW_PITCH * env;
        float c = (float) Math.cos(a);
        float s = (float) Math.sin(a);
        float neckY = HIP_Y * (1.0f - c);
        float neckZ = -HIP_Y * s;
        set(out, BODY, 0.0f, neckY, neckZ, a, 0.0f, 0.0f);
        set(out, HEAD, 0.0f, neckY, neckZ, a + BOW_NOD * env, 0.0f, 0.0f);
        float shoulderY = (HIP_Y - SHOULDER_Y) * (1.0f - c);
        float shoulderZ = -(HIP_Y - SHOULDER_Y) * s;
        set(out, RIGHT_ARM, -BOW_ARM_OUT * env, shoulderY, shoulderZ, BOW_ARM * env, 0.0f, 0.0f);
        set(out, LEFT_ARM, BOW_ARM_OUT * env, shoulderY, shoulderZ, BOW_ARM * env, 0.0f, 0.0f);
    }

    private static void sit(float t, boolean reducedMotion, float[] out) {
        float env = smoothstep(t / 0.30f);
        set(out, ROOT, 0.0f, SIT_DROP * env, 0.0f, 0.0f, 0.0f, 0.0f);
        set(out, RIGHT_LEG, 0.0f, 0.0f, 0.0f, SIT_LEG * env, SIT_SPREAD * env, 0.0f);
        set(out, LEFT_LEG, 0.0f, 0.0f, 0.0f, SIT_LEG * env, -SIT_SPREAD * env, 0.0f);
        set(out, RIGHT_ARM, -SIT_ARM_OUT * env, 0.0f, 0.0f, SIT_ARM * env, 0.0f, 0.0f);
        set(out, LEFT_ARM, SIT_ARM_OUT * env, 0.0f, 0.0f, SIT_ARM * env, 0.0f, 0.0f);
        set(out, BODY, 0.0f, 0.0f, 0.0f, 0.06f * env, 0.0f, 0.0f);
        set(out, HEAD, 0.0f, 0.0f, 0.0f, -0.04f * env, 0.0f, 0.0f);
    }

    private static void invocation(float t, boolean reducedMotion, float[] out) {
        float rise = smoothstep(t / 0.55f);
        float spread = smoothstep((t - 0.45f) / 0.60f);
        float bob = reducedMotion ? -INVOCATION_BOB : -INVOCATION_BOB * (0.5f + 0.5f * (float) Math.sin(t * 1.9f));
        set(out, ROOT, 0.0f, bob * rise, 0.0f, 0.0f, 0.0f, 0.0f);
        set(out, RIGHT_ARM, -INVOCATION_SHOULDER_OUT * rise, INVOCATION_SHOULDER_UP * rise, 0.0f,
                INVOCATION_XROT * rise, 0.0f, -INVOCATION_ZROT * spread);
        set(out, LEFT_ARM, INVOCATION_SHOULDER_OUT * rise, INVOCATION_SHOULDER_UP * rise, 0.0f,
                INVOCATION_XROT * rise, 0.0f, INVOCATION_ZROT * spread);
        set(out, BODY, 0.0f, 0.0f, 0.0f, INVOCATION_BODY * rise, 0.0f, 0.0f);
        set(out, HEAD, 0.0f, 0.0f, 0.0f, INVOCATION_HEAD * rise, 0.0f, 0.0f);
    }

    private static void set(float[] out, int part, float x, float y, float z, float xRot, float yRot, float zRot) {
        int i = part * STRIDE;
        out[i] = x; out[i + 1] = y; out[i + 2] = z;
        out[i + 3] = xRot; out[i + 4] = yRot; out[i + 5] = zRot;
    }

    private static float envelope(float t, float in, float out, float duration) {
        return clamp01(Math.min(smoothstep(t / in), smoothstep((duration - t) / out)));
    }

    private static float smoothstep(float x) {
        float v = clamp01(x);
        return v * v * (3.0f - 2.0f * v);
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }

    public static void pivot(int part, float[] dst) {
        switch (part) {
            case RIGHT_ARM: dst[0] = -SHOULDER_X; dst[1] = SHOULDER_Y; dst[2] = 0.0f; break;
            case LEFT_ARM: dst[0] = SHOULDER_X; dst[1] = SHOULDER_Y; dst[2] = 0.0f; break;
            case RIGHT_LEG: dst[0] = -1.9f; dst[1] = HIP_Y; dst[2] = 0.0f; break;
            case LEFT_LEG: dst[0] = 1.9f; dst[1] = HIP_Y; dst[2] = 0.0f; break;
            default: dst[0] = 0.0f; dst[1] = 0.0f; dst[2] = 0.0f; break;
        }
    }
}
