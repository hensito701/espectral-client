package es.spectral.menu.media;

import javax.sound.sampled.AudioFormat;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.mojang.blaze3d.audio.Channel;

import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.sounds.SoundSource;

import es.spectral.menu.Compat;
import es.spectral.menu.mixin.SoundEngineAccessor;
import es.spectral.menu.mixin.SoundManagerAccessor;

/** OpenAL streaming audio output via Minecraft's ChannelAccess pool (1.15.2 / 1.16.5). */
public final class MediaAudio {

    private static final Logger LOGGER = LogManager.getLogger("espectral-media");
    private static final MediaAudio INSTANCE = new MediaAudio();
    private static final AudioFormat FALLBACK_FORMAT = new AudioFormat(44100.0F, 16, 2, true, false);

    private static final int STATE_IDLE = 0;
    private static final int STATE_REQUESTED = 1;
    private static final int STATE_ACTIVE = 2;

    private MediaRing ring;
    private AudioFormat format = FALLBACK_FORMAT;
    private ChannelAccess.ChannelHandle handle;
    private int state = STATE_IDLE;
    private boolean paused;
    private float volume = 0.7F;
    private float appliedVolume = -1.0F;
    private boolean ducked;

    private MediaAudio() {}
    public static MediaAudio get() { return INSTANCE; }

    public synchronized void startStreaming(MediaRing ring, MediaDecoder decoder, float volume) {
        this.ring = ring;
        this.format = decoder == null || decoder.format() == null ? FALLBACK_FORMAT : decoder.format();
        this.volume = volume;
        this.paused = false;
        this.state = STATE_REQUESTED;
        this.appliedVolume = -1.0F;
        acquire();
    }

    private void acquire() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getSoundManager() == null) return;
        try {
            SoundEngine engine = ((SoundManagerAccessor) minecraft.getSoundManager()).espectral$soundEngine();
            if (engine == null) return;
            ChannelAccess access = ((SoundEngineAccessor) engine).espectral$channelAccess();
            if (access == null) return;
            Compat.createStreamingHandle(access, created -> {
                synchronized (MediaAudio.this) {
                    if (state != STATE_REQUESTED || created == null) {
                        if (created != null) stopHandle(created);
                        return;
                    }
                    this.handle = created;
                    this.state = STATE_ACTIVE;
                    created.execute(channel -> {
                        channel.attachBufferStream(new MediaStream(this.ring, this.format));
                        channel.setRelative(true);
                        channel.disableAttenuation();
                        channel.setVolume(effectiveVolume());
                        channel.play();
                        if (paused) channel.pause();
                    });
                }
            });
        } catch (Throwable e) {
            LOGGER.warn("Could not acquire a streaming channel: {}", e.toString());
            this.state = STATE_IDLE;
        }
    }

    private float effectiveVolume() {
        Minecraft minecraft = Minecraft.getInstance();
        float master = 1.0F;
        if (minecraft != null && minecraft.options != null) {
            master = minecraft.options.getSoundSourceVolume(SoundSource.MASTER);
        }
        return Math.max(0.0F, Math.min(1.0F, volume * master));
    }

    public synchronized void applyVolume(float value) {
        this.volume = value;
        pushVolume();
    }

    private void pushVolume() {
        ChannelAccess.ChannelHandle current = this.handle;
        if (current == null || state != STATE_ACTIVE) return;
        float want = effectiveVolume();
        if (Math.abs(want - appliedVolume) < 0.005F) return;
        appliedVolume = want;
        current.execute(channel -> channel.setVolume(want));
    }

    public synchronized void setPaused(boolean value) {
        this.paused = value;
        ChannelAccess.ChannelHandle current = this.handle;
        if (current == null || state != STATE_ACTIVE) return;
        current.execute(channel -> {
            if (value) channel.pause();
            else channel.unpause();
        });
    }

    public synchronized void stopStreaming() {
        ChannelAccess.ChannelHandle current = this.handle;
        this.handle = null;
        this.state = STATE_IDLE;
        this.appliedVolume = -1.0F;
        if (current != null) stopHandle(current);
    }

    private static void stopHandle(ChannelAccess.ChannelHandle handle) {
        try {
            if (!handle.isStopped()) handle.execute(Channel::stop);
        } catch (Throwable e) {
            LOGGER.debug("Channel stop failed: {}", e.toString());
        }
    }

    public void duckVanillaMusic(boolean duck) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getSoundManager() == null) return;
        if (duck == ducked) return;
        ducked = duck;
        if (duck) {
            minecraft.getMusicManager().stopPlaying();
            minecraft.getSoundManager().stop(null, SoundSource.MUSIC);
        }
    }

    public synchronized void tick(Minecraft minecraft) {
        if (state == STATE_IDLE || minecraft == null || minecraft.getSoundManager() == null) return;
        if (state == STATE_REQUESTED) return;
        ChannelAccess.ChannelHandle current = this.handle;
        if (current == null || current.isStopped()) {
            this.handle = null;
            this.state = STATE_REQUESTED;
            this.appliedVolume = -1.0F;
            acquire();
            return;
        }
        pushVolume();
        boolean wantDuck = MediaPlayer.get().isPlaying() && !MediaPlayer.get().isPaused()
                && MediaPlayer.get().duckMusic();
        if (ducked != wantDuck) duckVanillaMusic(wantDuck);
    }
}
