package es.spectral.menu.media;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.fabricmc.loader.api.FabricLoader;

/** Shared music folder resolution (Java 8 port). */
public final class MediaPaths {

    public static final String MUSIC_DIR_PROPERTY = "espectral.music.dir";

    private static final Logger LOGGER = LogManager.getLogger("espectral-media");
    private static Path cached;

    private MediaPaths() {}

    public static synchronized Path musicDir() {
        if (cached != null) return cached;
        Path dir = null;
        String property = System.getProperty(MUSIC_DIR_PROPERTY);
        if (property != null && !property.trim().isEmpty()) {
            try {
                dir = Paths.get(property);
            } catch (Exception e) {
                LOGGER.warn("Ignoring invalid {}={}: {}", MUSIC_DIR_PROPERTY, property, e.toString());
            }
        }
        if (dir == null) {
            dir = FabricLoader.getInstance().getGameDir().resolve("music");
        }
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            LOGGER.warn("Could not create music folder {}: {}", dir, e.toString());
        }
        cached = dir;
        return dir;
    }

    public static void openFolder() {
        Path dir = musicDir();
        try {
            es.spectral.menu.Compat.openPath(dir);
        } catch (Throwable e) {
            LOGGER.warn("Could not open music folder {}: {}", dir, e.toString());
        }
    }
}
