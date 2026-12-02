package es.spectral.menu;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;

import es.spectral.menu.cosmetics.Cosmetics;
import es.spectral.menu.ui.EmoteWheelScreen;

/** Local-only emotes (MVP cosmetics) for MC 1.15.2 / 1.16.5. */
public final class EmoteEngine {

    private static final Logger LOGGER = LogManager.getLogger("espectral-emotes");
    public static final String PREVIEW_PROPERTY = "espectral.emotes.preview";
    public static final String[] EMOTES = {
            EmotePose.WAVE, EmotePose.BOW, EmotePose.CLAP, EmotePose.SIT, EmotePose.INVOCATION};

    private static final EmoteEngine INSTANCE = new EmoteEngine();

    private final float[] pose = new float[EmotePose.PARTS * EmotePose.STRIDE];
    private volatile String active;
    private volatile long startedMillis;
    private int lastHurtTime;
    private long wheelClosedAt;

    private EmoteEngine() {}
    public static EmoteEngine getInstance() { return INSTANCE; }

    public String active() { return active; }
    public void noteWheelClosed() { this.wheelClosedAt = System.currentTimeMillis(); }

    public static boolean canEmote() {
        boolean mvp = Cosmetics.ownMvp();
        if (!mvp && FabricLoader.getInstance().isDevelopmentEnvironment()
                && Boolean.getBoolean(PREVIEW_PROPERTY)) {
            mvp = true;
        }
        return mvp && Cosmetics.emotesEnabled();
    }

    public void onClientTick(Minecraft minecraft) {
        if (EspectralClient.EMOTE_KEY == null) return;
        Screen current = Compat.getScreen(minecraft);
        if (EspectralClient.EMOTE_KEY.consumeClick()) {
            if (current instanceof EmoteWheelScreen) {
                current.onClose();
            } else if (minecraft.player != null && current == null
                    && System.currentTimeMillis() - wheelClosedAt > 250) {
                if (canEmote()) {
                    Compat.open(minecraft, new EmoteWheelScreen());
                } else {
                    LOGGER.debug("Emote wheel suppressed: emotes not unlocked");
                }
            }
        }
        String id = active;
        if (id == null) {
            if (minecraft.player != null) this.lastHurtTime = minecraft.player.hurtTime;
            return;
        }
        if (stopCheck(minecraft, current)) {
            stop();
        } else if (minecraft.player != null) {
            this.lastHurtTime = minecraft.player.hurtTime;
        }
    }

    public void start(String id) {
        this.active = id;
        this.startedMillis = System.currentTimeMillis();
        Minecraft minecraft = Minecraft.getInstance();
        this.lastHurtTime = minecraft.player != null ? minecraft.player.hurtTime : 0;
    }

    public void stop() { this.active = null; }

    private boolean stopCheck(Minecraft minecraft, Screen current) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) return true;
        if (player.isSpectator() || !player.isAlive() || player.removed) return true;
        if (player.hurtTime > this.lastHurtTime) return true;
        if (current != null && !(current instanceof EmoteWheelScreen)) return true;
        Options options = minecraft.options;
        return options.keyUp.isDown() || options.keyDown.isDown()
                || options.keyLeft.isDown() || options.keyRight.isDown()
                || options.keyJump.isDown() || options.keyShift.isDown()
                || options.keyAttack.isDown() || options.keyUse.isDown();
    }

    public void pose(PlayerModel<?> model, LivingEntity entity) {
        String id = active;
        if (id == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || entity == null || entity.isSpectator() || entity.getId() != player.getId()) return;
        if (!canEmote()) return;

        float t = (System.currentTimeMillis() - startedMillis) / 1000.0f;
        float d = EmotePose.duration(id);
        if (d > 0.0f && t >= d) {
            stop();
            return;
        }
        float weight = EmotePose.blendWeight(id, t);
        if (weight <= 0.0f) return;
        if (!EmotePose.write(id, t, Cosmetics.reducedMotion(), pose)) return;

        int rIdx = EmotePose.ROOT * EmotePose.STRIDE;
        float rootX = pose[rIdx] * weight;
        float rootY = pose[rIdx + 1] * weight;
        float rootZ = pose[rIdx + 2] * weight;

        for (int part = 0; part < EmotePose.ROOT; part++) {
            int i = part * EmotePose.STRIDE;
            ModelPart p = partOf(model, part);
            if (p == null) continue;
            p.x += rootX;
            p.y += rootY;
            p.z += rootZ;
            if (pose[i] == 0.0f && pose[i + 1] == 0.0f && pose[i + 2] == 0.0f
                    && pose[i + 3] == 0.0f && pose[i + 4] == 0.0f && pose[i + 5] == 0.0f) {
                continue;
            }
            p.x += pose[i] * weight;
            p.y += pose[i + 1] * weight;
            p.z += pose[i + 2] * weight;
            if (EmotePose.additiveRotation(part)) {
                p.xRot += pose[i + 3] * weight;
                p.yRot += pose[i + 4] * weight;
                p.zRot += pose[i + 5] * weight;
            } else {
                p.xRot = lerp(p.xRot, pose[i + 3], weight);
                p.yRot = lerp(p.yRot, pose[i + 4], weight);
                p.zRot = lerp(p.zRot, pose[i + 5], weight);
            }
        }
        // Sync 1.15.2 / 1.16.5 sibling overlay parts to the posed base parts.
        model.hat.copyFrom(model.head);
        model.jacket.copyFrom(model.body);
        model.leftSleeve.copyFrom(model.leftArm);
        model.rightSleeve.copyFrom(model.rightArm);
        model.leftPants.copyFrom(model.leftLeg);
        model.rightPants.copyFrom(model.rightLeg);
    }

    private static ModelPart partOf(PlayerModel<?> model, int part) {
        switch (part) {
            case EmotePose.BODY: return model.body;
            case EmotePose.HEAD: return model.head;
            case EmotePose.RIGHT_ARM: return model.rightArm;
            case EmotePose.LEFT_ARM: return model.leftArm;
            case EmotePose.RIGHT_LEG: return model.rightLeg;
            case EmotePose.LEFT_LEG: return model.leftLeg;
            default: return null;
        }
    }

    private static float lerp(float from, float to, float weight) {
        return from + (to - from) * weight;
    }
}
