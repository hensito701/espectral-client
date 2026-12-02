package es.spectral.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.glfw.GLFW;

import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import es.spectral.menu.mixin.OptionsAccessor;

/** Mod entrypoint for Espectral Client on Fabric 1.15.2 / 1.16.5. */
public final class EspectralClient implements ClientModInitializer {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");
    private static final String ESPECTRAL_CATEGORY = "key.category.espectral-menu.espectral";
    private static final String GAMEPLAY_CATEGORY = "key.categories.gameplay";

    public static KeyMapping CLIENT_KEY;
    public static KeyMapping ZOOM_KEY;
    public static KeyMapping EMOTE_KEY;
    public static KeyMapping MEDIA_PLAY_KEY;
    public static KeyMapping MEDIA_NEXT_KEY;
    public static KeyMapping MEDIA_PREV_KEY;
    public static KeyMapping AGENT_PAUSE_KEY;

    private static boolean clientKeyRegistered = false;

    @Override
    public void onInitializeClient() {
        CLIENT_KEY = new KeyMapping("key.espectral.client", Keys.keyboard(), GLFW.GLFW_KEY_RIGHT_SHIFT, GAMEPLAY_CATEGORY);
        ZOOM_KEY = new KeyMapping("key.espectral.zoom", Keys.keyboard(), GLFW.GLFW_KEY_Z, GAMEPLAY_CATEGORY);
        EMOTE_KEY = new KeyMapping("key.espectral.emotes", Keys.keyboard(), GLFW.GLFW_KEY_B, ESPECTRAL_CATEGORY);
        MEDIA_PLAY_KEY = new KeyMapping("key.espectral.media.play", Keys.keyboard(), GLFW.GLFW_KEY_K, ESPECTRAL_CATEGORY);
        MEDIA_NEXT_KEY = new KeyMapping("key.espectral.media.next", Keys.keyboard(), GLFW.GLFW_KEY_PERIOD, ESPECTRAL_CATEGORY);
        MEDIA_PREV_KEY = new KeyMapping("key.espectral.media.prev", Keys.keyboard(), GLFW.GLFW_KEY_COMMA, ESPECTRAL_CATEGORY);
        if (es.spectral.menu.agent.AgentRuntime.enabled()) {
            AGENT_PAUSE_KEY = new KeyMapping("key.espectral.agent.pause", Keys.keyboard(),
                    GLFW.GLFW_KEY_F8, ESPECTRAL_CATEGORY);
        }
        String version = EspectralBrand.modVersion();
        if (version == null) version = "dev";
        LOGGER.info("Initializing Espectral Client mod (v{}, brand={})", version, EspectralBrand.brand());
        ClientConfig.getInstance().load();
    }

    public static void ensureClientKeyRegistered() {
        if (clientKeyRegistered || CLIENT_KEY == null || ZOOM_KEY == null
                || EMOTE_KEY == null || MEDIA_PLAY_KEY == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) return;
        KeyMapping[] all = allKeys();
        KeyMapping[] current = minecraft.options.keyMappings;
        int missing = 0;
        for (KeyMapping key : all) {
            boolean present = false;
            for (KeyMapping mapping : current) {
                if (mapping == key) { present = true; break; }
            }
            if (!present) missing++;
        }
        if (missing == 0) {
            clientKeyRegistered = true;
            return;
        }
        KeyMapping[] extended = Arrays.copyOf(current, current.length + missing);
        int at = current.length;
        for (KeyMapping key : all) {
            boolean present = false;
            for (KeyMapping mapping : current) {
                if (mapping == key) { present = true; break; }
            }
            if (!present) extended[at++] = key;
        }
        ((OptionsAccessor) minecraft.options).espectral$setKeyMappings(extended);
        KeyMapping.resetMapping();
    }

    private static KeyMapping[] allKeys() {
        List<KeyMapping> keys = new ArrayList<>();
        keys.add(CLIENT_KEY);
        keys.add(ZOOM_KEY);
        keys.add(EMOTE_KEY);
        if (MEDIA_PLAY_KEY != null) keys.add(MEDIA_PLAY_KEY);
        if (MEDIA_NEXT_KEY != null) keys.add(MEDIA_NEXT_KEY);
        if (MEDIA_PREV_KEY != null) keys.add(MEDIA_PREV_KEY);
        if (AGENT_PAUSE_KEY != null) keys.add(AGENT_PAUSE_KEY);
        return keys.toArray(new KeyMapping[0]);
    }
}
