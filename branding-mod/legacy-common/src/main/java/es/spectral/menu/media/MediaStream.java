package es.spectral.menu.media;

import java.io.IOException;
import java.nio.ByteBuffer;

import javax.sound.sampled.AudioFormat;

import net.minecraft.client.sounds.AudioStream;

/** Bridge between MediaRing and Minecraft's OpenAL streaming channel (1.15.2 / 1.16.5). */
final class MediaStream implements AudioStream {

    private final MediaRing ring;
    private final AudioFormat format;
    private final byte[] scratch = new byte[176_400];

    MediaStream(MediaRing ring, AudioFormat format) {
        this.ring = ring;
        this.format = format;
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        int want = Math.min(size, scratch.length);
        int n = ring.read(scratch, 0, want);
        if (n <= 0) return null;
        ByteBuffer buffer = ByteBuffer.allocateDirect(n);
        buffer.put(scratch, 0, n);
        buffer.flip();
        return buffer;
    }

    public ByteBuffer readAll() throws IOException {
        return read(scratch.length);
    }

    @Override
    public void close() throws IOException {
    }
}
