package es.spectral.menu.media;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.sound.sampled.AudioFormat;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import fr.delthas.javamp3.Sound;

/** Streaming MP3 decode thread (Java 8 port). */
final class MediaDecoder {

    private static final Logger LOGGER = LogManager.getLogger("espectral-media");

    private final MediaRing ring;
    private volatile Thread thread;
    private volatile boolean running;
    private volatile boolean eof;
    private volatile String error;
    private volatile AudioFormat format;

    MediaDecoder(MediaRing ring) {
        this.ring = ring;
    }

    synchronized void open(Path path) {
        stop();
        ring.clear();
        eof = false;
        error = null;
        Sound sound;
        try {
            InputStream in = new BufferedInputStream(Files.newInputStream(path), 32 * 1024);
            sound = new Sound(Mp3Header.skipId3v2(in));
        } catch (Throwable e) {
            this.error = e.toString();
            LOGGER.warn("Cannot open {}: {}", path.getFileName(), e.toString());
            return;
        }
        this.format = sound.getAudioFormat();
        running = true;
        Thread t = new Thread(() -> decodeLoop(sound, path), "espectral-media-decode");
        t.setDaemon(true);
        this.thread = t;
        t.start();
    }

    AudioFormat format() { return format; }

    synchronized void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            t.interrupt();
            try {
                t.join(400L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    boolean atEof() { return eof; }
    String error() { return error; }

    private void decodeLoop(Sound sound, Path path) {
        byte[] chunk = new byte[16 * 1024];
        try (Sound open = sound) {
            while (running) {
                if (ring.awaitRoom(250) <= 0) continue;
                int n = open.read(chunk, 0, chunk.length);
                if (n < 0) {
                    eof = true;
                    break;
                }
                int written = 0;
                while (written < n && running) {
                    int w = ring.write(chunk, written, n - written);
                    written += w;
                    if (w == 0) ring.awaitRoom(250);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable e) {
            if (running) {
                error = e.toString();
                LOGGER.warn("MP3 decode failed for {}: {}", path.getFileName(), e.toString());
            }
        } finally {
            if (running) eof = true;
        }
    }
}
