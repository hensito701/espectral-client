package es.spectral.menu;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;

/** User-selected title-menu background pack loader (still + animated frames, Java 8 port). */
public final class MenuBackground {

    public static final ResourceLocation ID = new ResourceLocation("espectral-menu", "menu_bg");
    private static final Logger LOGGER = LogManager.getLogger("espectral-menu");

    private static final ResourceLocation[] FRAME_IDS = {
            new ResourceLocation("espectral-menu", "menu_bg_0"),
            new ResourceLocation("espectral-menu", "menu_bg_1"),
            new ResourceLocation("espectral-menu", "menu_bg_2"),
            new ResourceLocation("espectral-menu", "menu_bg_3"),
    };

    private static final int RING = 4;
    private static final int DEFAULT_FPS = 24;
    private static final Pattern PACK_ID_RE = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private enum Kind { IMAGE, FRAMES }
    private enum State { IDLE, LOADING, READY, ABSENT }

    private static final class Source {
        final Path path; final Kind kind; final int fps, frameCount, w, h;
        Source(Path path, Kind kind, int fps, int frameCount, int w, int h) {
            this.path = path; this.kind = kind; this.fps = fps;
            this.frameCount = frameCount; this.w = w; this.h = h;
        }
    }

    private static final class Decoded {
        final Path path; final NativeImage image;
        Decoded(Path path, NativeImage image) { this.path = path; this.image = image; }
    }

    private static final class Frame {
        final int gen; final NativeImage img;
        Frame(int gen, NativeImage img) { this.gen = gen; this.img = img; }
    }

    private static State state = State.IDLE;
    private static String sourceId;
    private static boolean sourceResolved;
    private static boolean resolvePending;
    private static Source cachedSource;
    private static int width;
    private static int height;
    private static long readyAtMs;
    private static final AtomicInteger generation = new AtomicInteger();

    private static final AtomicReferenceArray<Frame> ring = new AtomicReferenceArray<>(RING);
    private static final AtomicLong produced = new AtomicLong();
    private static final AtomicLong consumed = new AtomicLong();
    private static volatile boolean streaming;
    private static volatile Throwable streamError;
    private static final DynamicTexture[] frameTextures = new DynamicTexture[RING];
    private static ResourceLocation currentFrameId;
    private static int fps = DEFAULT_FPS;
    private static int frameTotal;
    private static long streamStartMs;

    private MenuBackground() {}

    private static String currentSourceId(Minecraft minecraft) {
        String override = System.getProperty("espectral.menu.background");
        if (override != null && !override.trim().isEmpty()) return override;
        String packId = null;
        try {
            packId = ClientConfig.getInstance().backgroundPack();
        } catch (Throwable ignored) {
        }
        return packId == null || packId.isEmpty() || minecraft.gameDirectory == null ? null : packId;
    }

    private static Source resolveSource(String id, Minecraft minecraft) {
        Path p = Paths.get(id);
        if (Files.isRegularFile(p)) return new Source(p, Kind.IMAGE, 0, 1, 0, 0);
        Source pack = readPack(p);
        if (pack != null) return pack;
        if (PACK_ID_RE.matcher(id).matches()) {
            return readPack(minecraft.gameDirectory.toPath()
                    .resolve("config").resolve("espectral-menu-bg").resolve(id));
        }
        return null;
    }

    private static Source readPack(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        Path metaFile = dir.resolve("pack.json");
        if (!Files.isRegularFile(metaFile)) return null;
        try {
            String raw = new String(Files.readAllBytes(metaFile), StandardCharsets.UTF_8);
            JsonObject meta = new JsonParser().parse(raw).getAsJsonObject();
            String type = meta.has("type") ? meta.get("type").getAsString() : "";
            if ("image".equals(type)) {
                Path img = dir.resolve("image.png");
                return Files.isRegularFile(img) ? new Source(img, Kind.IMAGE, 0, 1, 0, 0) : null;
            }
            if ("frames".equals(type)) {
                int frames = meta.has("frame_count") ? meta.get("frame_count").getAsInt() : 0;
                int f = meta.has("fps") ? meta.get("fps").getAsInt() : DEFAULT_FPS;
                int w = meta.has("width") ? meta.get("width").getAsInt() : 0;
                int h = meta.has("height") ? meta.get("height").getAsInt() : 0;
                if (frames < 1 || w <= 0 || h <= 0) return null;
                f = Math.max(1, Math.min(60, f));
                if (!Files.isRegularFile(frameFile(dir, 0))) return null;
                return new Source(dir, Kind.FRAMES, f, frames, w, h);
            }
        } catch (Exception e) {
            LOGGER.warn("[espectral] unreadable background pack {}: {}", dir, e.toString());
        }
        return null;
    }

    private static Path frameFile(Path dir, int index) {
        return dir.resolve("frames").resolve(String.format("%04d.png", index + 1));
    }

    public static void request(Minecraft minecraft) {
        if (minecraft == null) return;
        String id;
        try { id = currentSourceId(minecraft); } catch (Throwable t) { id = null; }
        if (!Objects.equals(id, sourceId)) {
            releaseInternal(minecraft);
            sourceId = id;
            sourceResolved = false;
            resolvePending = false;
            cachedSource = null;
        }
        if (id == null) return;
        if (!sourceResolved) {
            if (!resolvePending) {
                resolvePending = true;
                final String wanted = id;
                final int gen = generation.get();
                CompletableFuture
                        .supplyAsync(() -> {
                            try { return resolveSource(wanted, minecraft); }
                            catch (Throwable t) { return null; }
                        }, Util.backgroundExecutor())
                        .whenCompleteAsync((resolved, err) -> acceptSource(wanted, gen, resolved), minecraft);
            }
            return;
        }
        final Source src = cachedSource;
        if (src == null) return;
        if (state == State.IDLE) {
            state = State.LOADING;
            if (src.kind == Kind.IMAGE) {
                final int gen = generation.get();
                CompletableFuture
                        .supplyAsync(() -> decodeImage(src.path), Util.backgroundExecutor())
                        .whenCompleteAsync((found, error) -> upload(minecraft, gen, found, error), minecraft);
            } else {
                startStream(minecraft, src);
            }
        }
        pumpFrames(minecraft);
    }

    private static void acceptSource(String id, int gen, Source resolved) {
        if (gen != generation.get() || !Objects.equals(id, sourceId)) return;
        cachedSource = resolved;
        resolvePending = false;
        sourceResolved = true;
    }

    private static Decoded decodeImage(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            return new Decoded(path, NativeImage.read(in));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[espectral] menu background unreadable {}: {}", path, e.toString());
            return null;
        }
    }

    private static void upload(Minecraft minecraft, int gen, Decoded found, Throwable error) {
        if (gen != generation.get() || state != State.LOADING) {
            if (found != null) found.image.close();
            return;
        }
        if (error != null || found == null) {
            state = State.ABSENT;
            return;
        }
        try {
            int w = found.image.getWidth();
            int h = found.image.getHeight();
            DynamicTexture texture = new DynamicTexture(found.image);
            minecraft.getTextureManager().register(ID, texture);
            width = w;
            height = h;
            readyAtMs = Util.getMillis();
            state = State.READY;
        } catch (RuntimeException e) {
            found.image.close();
            state = State.ABSENT;
        }
    }

    private static void startStream(Minecraft minecraft, Source source) {
        boolean reduced;
        try { reduced = ClientConfig.getInstance().reducedMotion(); } catch (Throwable t) { reduced = false; }
        fps = source.fps;
        frameTotal = reduced ? 1 : source.frameCount;
        width = source.w;
        height = source.h;
        streamStartMs = Util.getMillis();
        produced.set(0);
        consumed.set(0);
        streamError = null;
        currentFrameId = null;
        streaming = true;
        Path dir = source.path;
        int total = frameTotal;
        final int gen = generation.get();
        CompletableFuture.runAsync(() -> produce(dir, total, gen), Util.backgroundExecutor())
                .whenComplete((v, err) -> { if (err != null && streamAlive(gen)) streamError = err; });
    }

    private static boolean streamAlive(int gen) {
        return streaming && gen == generation.get();
    }

    private static void produce(Path dir, int total, int gen) {
        for (long i = 0; streamAlive(gen); i++) {
            if (total == 1 && i > 0) return;
            while (streamAlive(gen) && produced.get() - consumed.get() >= RING) {
                try { Thread.sleep(4); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
            if (!streamAlive(gen)) return;
            NativeImage img;
            try (InputStream in = Files.newInputStream(frameFile(dir, (int) (i % total)))) {
                img = NativeImage.read(in);
            } catch (IOException | RuntimeException e) {
                if (streamAlive(gen)) streamError = e;
                return;
            }
            if (!streamAlive(gen)) { img.close(); return; }
            int slot = (int) (i % RING);
            Frame ours = new Frame(gen, img);
            for (int attempt = 0; attempt < RING + 1; attempt++) {
                if (ring.compareAndSet(slot, null, ours)) {
                    produced.incrementAndGet();
                    if (!streamAlive(gen)) {
                        Frame orphan = ring.compareAndSet(slot, ours, null) ? ours : null;
                        if (orphan != null) orphan.img.close();
                        return;
                    }
                    img = null;
                    break;
                }
                Frame occupant = ring.get(slot);
                if (occupant != null && !streamAlive(occupant.gen)
                        && ring.compareAndSet(slot, occupant, null)) {
                    occupant.img.close();
                    continue;
                }
                break;
            }
            if (img != null) { img.close(); return; }
        }
    }

    private static void pumpFrames(Minecraft minecraft) {
        if (!streaming || frameTotal <= 0) return;
        long elapsed = Util.getMillis() - streamStartMs;
        long want = elapsed * fps / 1000;
        int gen = generation.get();
        TextureManager tm = minecraft.getTextureManager();
        while (consumed.get() <= want && consumed.get() < produced.get()) {
            long i = consumed.get();
            int slot = (int) (i % RING);
            Frame frame = ring.getAndSet(slot, null);
            consumed.incrementAndGet();
            if (frame == null) continue;
            NativeImage img = frame.img;
            if (frame.gen != gen) { img.close(); continue; }
            DynamicTexture tex = frameTextures[slot];
            if (tex == null) {
                tex = new DynamicTexture(img.getWidth(), img.getHeight(), true);
                frameTextures[slot] = tex;
                tm.register(FRAME_IDS[slot], tex);
            }
            try {
                tex.setPixels(img);
                tex.upload();
            } catch (Exception e) {
                img.close();
                continue;
            }
            currentFrameId = FRAME_IDS[slot];
            if (state == State.LOADING) {
                readyAtMs = Util.getMillis();
                state = State.READY;
            }
        }
        if (streamError != null && currentFrameId == null && consumed.get() >= produced.get()) {
            state = State.ABSENT;
        }
    }

    public static void release() {
        releaseInternal(Minecraft.getInstance());
        sourceId = null;
        sourceResolved = false;
        cachedSource = null;
    }

    public static void releaseIfHeld() {
        if (state != State.IDLE || sourceId != null || resolvePending || cachedSource != null) {
            release();
        }
    }

    private static void releaseInternal(Minecraft minecraft) {
        generation.incrementAndGet();
        streaming = false;
        resolvePending = false;
        produced.set(0);
        consumed.set(0);
        for (int i = 0; i < RING; i++) {
            Frame frame = ring.getAndSet(i, null);
            if (frame != null) frame.img.close();
            frameTextures[i] = null;
        }
        if (minecraft != null) {
            TextureManager tm = minecraft.getTextureManager();
            try { tm.release(ID); } catch (Throwable ignored) {}
            for (ResourceLocation id : FRAME_IDS) {
                try { tm.release(id); } catch (Throwable ignored) {}
            }
        }
        currentFrameId = null;
        streamError = null;
        state = State.IDLE;
        width = 0;
        height = 0;
        readyAtMs = 0;
    }

    public static boolean ready() { return state == State.READY; }
    public static ResourceLocation texture() { return currentFrameId != null ? currentFrameId : ID; }
    public static int width() { return width; }
    public static int height() { return height; }
    public static long readyAtMs() { return readyAtMs; }
}
