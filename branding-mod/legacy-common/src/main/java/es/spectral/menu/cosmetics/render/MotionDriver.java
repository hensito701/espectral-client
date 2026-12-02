package es.spectral.menu.cosmetics.render;

/** Motion drivers: Minecraft-free math for animated cosmetic bones (Java 8 port). */
public final class MotionDriver {

    public static final byte AXIS_X = 0;
    public static final byte AXIS_Y = 1;
    public static final byte AXIS_Z = 2;

    public static final byte TYPE_SWING = 0;
    public static final byte TYPE_REACT = 1;
    public static final byte TYPE_HEAD_TURN = 2;
    public static final byte TYPE_LAND = 3;
    public static final byte TYPE_FLAP = 4;

    private static final String[] NAMES = {"swing", "react", "head_turn", "land", "flap"};
    static final float SWAY_RATE = 0.08f;
    static final float SWAY_SPEED = 0.08f;
    static final float FLAP_RATE = 0.2f;
    static final float FALLING_SPEED = 0.12f;

    private MotionDriver() {}

    public static final class Spec {
        public byte type;
        public byte axis = AXIS_X;
        public float rest, min, max;
        public float stiffness = 0.18f;
        public float damping = 0.82f;
        public float drag, fall, turn, sway;
        public final float[] sneak = new float[3];
        public final float[] sprint = new float[3];
        public final float[] airborne = new float[3];
        public final float[] glide = new float[3];
        public final float[] swim = new float[3];
        public float rate = 0.2f;
        public float gain, maxAngle = 30f, decay = 0.8f;
        public float impulse;
        public float closed, open, beat, beatSpeed = 0.3f;
    }

    public static final class State {
        public float angle;
        public float vel;
        public float rx, ry, rz;
        public float amount;
    }

    public static final class Input {
        public boolean sneak, sprint, airborne, glide, swim;
        public float speed;
        public float fallSpeed;
        public float yawDelta;
        public float headYawDelta;
        public boolean landing;
        public float ageInTicks;
    }

    public static int typeOf(String name) {
        if (name == null) return -1;
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equals(name)) return i;
        }
        return -1;
    }

    public static byte axisOf(String name) {
        if ("y".equals(name)) return AXIS_Y;
        if ("z".equals(name)) return AXIS_Z;
        return AXIS_X;
    }

    public static void step(Spec s, State st, Input in) {
        switch (s.type) {
            case TYPE_SWING: stepSwing(s, st, in); break;
            case TYPE_REACT: stepReact(s, st, in); break;
            case TYPE_HEAD_TURN: stepHeadTurn(s, st, in); break;
            case TYPE_LAND: stepLand(s, st, in); break;
            case TYPE_FLAP: stepFlap(s, st, in); break;
            default: break;
        }
    }

    private static void stepSwing(Spec s, State st, Input in) {
        float target = s.rest + s.drag * in.speed + s.fall * in.fallSpeed + idleSway(s, in);
        st.vel += (target - st.angle) * s.stiffness;
        st.vel *= s.damping;
        st.vel += s.turn * in.yawDelta;
        st.angle += st.vel;
        float lo = Math.min(s.min, s.max), hi = Math.max(s.min, s.max);
        if (st.angle < lo) {
            st.angle = lo;
            if (st.vel < 0f) st.vel = 0f;
        } else if (st.angle > hi) {
            st.angle = hi;
            if (st.vel > 0f) st.vel = 0f;
        }
    }

    private static float idleSway(Spec s, Input in) {
        if (s.sway == 0f) return 0f;
        float idle = 1f - Math.min(1f, Math.abs(in.speed) / SWAY_SPEED);
        if (idle <= 0f) return 0f;
        return s.sway * (float) Math.sin(in.ageInTicks * SWAY_RATE) * idle;
    }

    private static void stepReact(Spec s, State st, Input in) {
        float tx = 0f, ty = 0f, tz = 0f;
        if (in.sneak) { tx += s.sneak[0]; ty += s.sneak[1]; tz += s.sneak[2]; }
        if (in.sprint) { tx += s.sprint[0]; ty += s.sprint[1]; tz += s.sprint[2]; }
        if (in.airborne) { tx += s.airborne[0]; ty += s.airborne[1]; tz += s.airborne[2]; }
        if (in.glide) { tx += s.glide[0]; ty += s.glide[1]; tz += s.glide[2]; }
        if (in.swim) { tx += s.swim[0]; ty += s.swim[1]; tz += s.swim[2]; }
        float r = Math.min(1f, Math.max(0.001f, s.rate));
        st.rx += (tx - st.rx) * r;
        st.ry += (ty - st.ry) * r;
        st.rz += (tz - st.rz) * r;
    }

    private static void stepHeadTurn(Spec s, State st, Input in) {
        float limit = Math.abs(s.maxAngle);
        st.angle = st.angle * s.decay + s.gain * in.headYawDelta;
        if (st.angle > limit) st.angle = limit;
        else if (st.angle < -limit) st.angle = -limit;
    }

    private static void stepLand(Spec s, State st, Input in) {
        st.angle *= s.decay;
        if (in.landing) st.angle += s.impulse;
    }

    private static void stepFlap(Spec s, State st, Input in) {
        float target;
        if (in.sneak) target = 0f;
        else if (in.glide || in.fallSpeed >= FALLING_SPEED) target = 1f;
        else if (in.sprint) target = 0.5f;
        else target = 0f;
        st.amount += (target - st.amount) * FLAP_RATE;
        if (st.amount < 0.0001f) st.amount = 0f;
        else if (st.amount > 0.9999f) st.amount = 1f;
        float base = s.closed + (s.open - s.closed) * st.amount;
        float beat = s.beat * (float) Math.sin(in.ageInTicks * s.beatSpeed) * st.amount;
        st.angle = base + beat;
    }

    public static void neutral(Spec s, State st) {
        st.vel = 0f;
        st.rx = st.ry = st.rz = 0f;
        st.amount = 0f;
        st.angle = s.type == TYPE_SWING ? s.rest : s.type == TYPE_FLAP ? s.closed : 0f;
    }

    public static void accumulate(Spec s, State st, float[] out) {
        float rx = 0f, ry = 0f, rz = 0f;
        if (s.type == TYPE_REACT) {
            rx = st.rx;
            ry = st.ry;
            rz = st.rz;
        } else {
            switch (s.axis) {
                case AXIS_Y: ry = st.angle; break;
                case AXIS_Z: rz = st.angle; break;
                default: rx = st.angle; break;
            }
        }
        out[0] = (float) Math.toRadians(rx);
        out[1] = (float) Math.toRadians(ry);
        out[2] = (float) Math.toRadians(rz);
    }
}
