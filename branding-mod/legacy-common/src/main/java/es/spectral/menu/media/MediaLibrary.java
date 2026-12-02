package es.spectral.menu.media;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Scans {@link MediaPaths#musicDir()} for .mp3 files (Java 8 port). */
public final class MediaLibrary {

    private static final Logger LOGGER = LogManager.getLogger("espectral-media");

    private volatile List<MediaTrack> tracks = Collections.emptyList();
    private volatile boolean scanning;
    private Thread worker;

    public List<MediaTrack> tracks() { return tracks; }
    public boolean isScanning() { return scanning; }

    public synchronized void scanAsync(Runnable onChange) {
        if (scanning) return;
        scanning = true;
        worker = new Thread(() -> {
            try {
                this.tracks = scan(MediaPaths.musicDir());
            } catch (Throwable e) {
                LOGGER.warn("Music scan failed: {}", e.toString());
            } finally {
                scanning = false;
            }
            if (onChange != null) onChange.run();
        }, "espectral-media-scan");
        worker.setDaemon(true);
        worker.start();
    }

    private static List<MediaTrack> scan(Path dir) {
        List<MediaTrack> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return Collections.emptyList();
        try (Stream<Path> walk = Files.walk(dir, 6)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> Mp3Header.isPlayableName(p.getFileName().toString()))
                    .limit(4000)
                    .forEach(p -> {
                        String id = dir.relativize(p).toString().replace('\\', '/');
                        String[] tags = Mp3Header.readTags(p);
                        long duration = Mp3Header.durationMs(p);
                        out.add(new MediaTrack(p, id, tags[0], tags[1], Math.max(0L, duration)));
                    });
        } catch (Exception e) {
            LOGGER.warn("Music folder walk failed: {}", e.toString());
        }
        out.sort(Comparator.comparing(MediaTrack::id, String.CASE_INSENSITIVE_ORDER));
        return Collections.unmodifiableList(out);
    }

    public MediaTrack byId(String id) {
        if (id == null || id.isEmpty()) return null;
        for (MediaTrack track : tracks) {
            if (track.id().equals(id)) return track;
        }
        return null;
    }
}
