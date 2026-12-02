package es.spectral.menu.media;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** MP3 container helpers: ID3v2/ID3v1 tags and frame-walked duration (Java 8 port). */
public final class Mp3Header {

    private static final int MAX_FRAMES = 400_000;

    private Mp3Header() {}

    public static boolean isPlayableName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".mp3");
    }

    public static String[] readTags(Path path) {
        String title = "";
        String artist = "";
        try (InputStream in = Files.newInputStream(path)) {
            byte[] head = readFully(in, 10);
            if (head != null && head.length == 10 && head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                int size = ((head[6] & 0x7F) << 21) | ((head[7] & 0x7F) << 14)
                        | ((head[8] & 0x7F) << 7) | (head[9] & 0x7F);
                byte[] tag = readFully(in, Math.min(size, 1 << 20));
                if (tag != null) {
                    title = id3v2Frame(tag, "TIT2");
                    artist = id3v2Frame(tag, "TPE1");
                }
            }
        } catch (Exception ignored) {
        }
        if (title.isEmpty() || artist.isEmpty()) {
            String[] v1 = readId3v1(path);
            if (title.isEmpty()) title = v1[0];
            if (artist.isEmpty()) artist = v1[1];
        }
        if (title.isEmpty()) {
            String file = path.getFileName() == null ? "" : path.getFileName().toString();
            int dot = file.lastIndexOf('.');
            title = dot > 0 ? file.substring(0, dot) : file;
        }
        return new String[] {title, artist};
    }

    private static String id3v2Frame(byte[] tag, String id) {
        int offset = 0;
        while (offset + 10 <= tag.length) {
            String frameId = new String(tag, offset, 4, StandardCharsets.ISO_8859_1);
            if (frameId.charAt(0) == 0) break;
            int frameSize = ((tag[offset + 4] & 0xFF) << 24) | ((tag[offset + 5] & 0xFF) << 16)
                    | ((tag[offset + 6] & 0xFF) << 8) | (tag[offset + 7] & 0xFF);
            if (frameSize <= 0 || offset + 10 + frameSize > tag.length) break;
            if (id.equals(frameId)) {
                int start = offset + 10;
                int enc = tag[start] & 0xFF;
                if (enc == 1 || enc == 2) {
                    return new String(tag, start + 1, frameSize - 1,
                            enc == 1 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_16BE)
                            .replace("\u0000", "").trim();
                }
                return new String(tag, start + 1, frameSize - 1,
                        enc == 3 ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1)
                        .replace("\u0000", "").trim();
            }
            offset += 10 + frameSize;
        }
        return "";
    }

    private static String[] readId3v1(Path path) {
        String[] out = {"", ""};
        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            if (raf.length() < 128) return out;
            raf.seek(raf.length() - 128);
            byte[] tag = new byte[128];
            raf.readFully(tag);
            if (tag[0] == 'T' && tag[1] == 'A' && tag[2] == 'G') {
                out[0] = new String(tag, 3, 30, StandardCharsets.ISO_8859_1).replace("\u0000", "").trim();
                out[1] = new String(tag, 33, 30, StandardCharsets.ISO_8859_1).replace("\u0000", "").trim();
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static InputStream skipId3v2(InputStream in) throws IOException {
        in.mark(10);
        byte[] head = new byte[10];
        int got = 0;
        while (got < head.length) {
            int n = in.read(head, got, head.length - got);
            if (n < 0) break;
            got += n;
        }
        if (got < head.length || head[0] != 'I' || head[1] != 'D' || head[2] != '3') {
            in.reset();
            return in;
        }
        long left = (((head[6] & 0x7F) << 21) | ((head[7] & 0x7F) << 14)
                | ((head[8] & 0x7F) << 7) | (head[9] & 0x7F))
                + ((head[5] & 0x10) != 0 ? 10 : 0);
        while (left > 0) {
            long n = in.skip(left);
            if (n <= 0) {
                if (in.read() < 0) throw new EOFException();
                n = 1;
            }
            left -= n;
        }
        return in;
    }

    public static long durationMs(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            BufferedInputStream buf = new BufferedInputStream(in, 64 * 1024);
            skipId3v2(buf);
            int b0 = buf.read();
            int b1 = buf.read();
            int b2 = buf.read();
            long totalFrames = 0L;
            double seconds = 0.0;
            int header = (b0 << 16) | (b1 << 8) | b2;
            int frames = 0;
            while (frames < MAX_FRAMES) {
                int h = header;
                int versionBits = (h >>> 19) & 0x3;
                int layerBits = (h >>> 17) & 0x3;
                int bitrateIndex = (h >>> 12) & 0xF;
                int rateIndex = (h >>> 10) & 0x3;
                int padding = (h >>> 9) & 0x1;
                int sampleRate = sampleRate(versionBits, rateIndex);
                int frameSamples = versionBits == 3 ? 1152 : 576;
                int bitrate = bitrateKbps(versionBits, layerBits, bitrateIndex);
                int frameLength = frameLength(versionBits, layerBits, bitrate, sampleRate, padding);
                if (sampleRate <= 0 || bitrate <= 0 || frameLength <= 0) {
                    int next = buf.read();
                    if (next < 0) break;
                    header = ((header << 8) | next) & 0xFFFFFF;
                    continue;
                }
                totalFrames++;
                seconds += frameSamples / (double) sampleRate;
                long toSkip = frameLength - 3L;
                while (toSkip > 0) {
                    long n = buf.skip(toSkip);
                    if (n <= 0) break;
                    toSkip -= n;
                }
                int h0 = buf.read();
                int h1 = buf.read();
                int h2 = buf.read();
                if (h2 < 0) break;
                header = (h0 << 16) | (h1 << 8) | h2;
                frames++;
            }
            return totalFrames == 0 ? -1L : Math.round(seconds * 1000.0);
        } catch (Exception e) {
            return -1L;
        }
    }

    private static int sampleRate(int versionBits, int rateIndex) {
        int[] v1 = {44100, 48000, 32000, 0};
        int[] v2 = {22050, 24000, 16000, 0};
        int[] v25 = {11025, 12000, 8000, 0};
        if (rateIndex == 3) return 0;
        switch (versionBits) {
            case 3: return v1[rateIndex];
            case 2: return v2[rateIndex];
            case 0: return v25[rateIndex];
            default: return 0;
        }
    }

    private static int bitrateKbps(int versionBits, int layerBits, int index) {
        if (index == 0 || index == 15 || layerBits != 1) return 0;
        int[] v1l3 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0};
        int[] v2l3 = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0};
        return versionBits == 3 ? v1l3[index] : v2l3[index];
    }

    private static int frameLength(int versionBits, int layerBits, int bitrateKbps, int sampleRate, int padding) {
        if (bitrateKbps <= 0 || sampleRate <= 0) return 0;
        int bitrate = bitrateKbps * 1000;
        return (versionBits == 3 ? 144 : 72) * bitrate / sampleRate + padding;
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int read = 0;
        while (read < len) {
            int n = in.read(out, read, len - read);
            if (n < 0) throw new EOFException();
            read += n;
        }
        return out;
    }
}
