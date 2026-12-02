package es.spectral.menu.geoip;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import es.spectral.menu.Compat;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Extras drawn on a multiplayer server row: ping in ms and country flag.
 */
public final class RowExtras {

    public static final String PING_KEY = "espectral.server.ping";
    public static final String COUNTRY_KEY_PREFIX = "espectral.country.";
    public static final String ATTRIBUTION_KEY = "espectral.geoip.attribution";
    public static final String ATTRIBUTION_URL_KEY = "espectral.geoip.attribution.url";
    public static final String ATTRIBUTION_URL = "https://db-ip.com";

    public static final int FLAG_W = 16;
    public static final int FLAG_H = 11;
    public static final int SLOT_H = FLAG_H;

    private static final int GAP = 3;
    private static final int PING_GAP = 4;
    private static final int ICON_BAND = 32;

    private static final int GREEN = 0xFF55FF55;
    private static final int YELLOW = 0xFFFFFF55;
    private static final int RED = 0xFFFF5555;

    private static final Set<String> NO_FLAG = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "AQ", "BL", "BQ", "CW", "GG", "IM", "JE", "MF", "SS", "SX", "XK")));

    private static final ConcurrentHashMap<String, String> COUNTRY = new ConcurrentHashMap<>();
    private static final int COUNTRY_CACHE_MAX = 2048;

    private RowExtras() {}

    public static void render(Object gfx, Font font, RowExtrasLayout layout, ServerData data,
            int contentX, int contentY, int contentRight, int mouseX, int mouseY) {
        if (gfx == null || font == null || layout == null || data == null) {
            return;
        }
        layout.reset();

        boolean incompatible = data.protocol != SharedConstants.getCurrentVersion().getProtocolVersion();
        int statusWidth = incompatible
                ? Compat.serverVersionWidth(font, data)
                : Compat.serverStatusWidth(font, data);
        int statusX = contentRight - 15 - statusWidth - 5;
        int pingRight = statusX - PING_GAP;

        long ping = pingMillis(data);
        int anchorLeft = pingRight;
        if (ping >= 0L) {
            Component label = Compat.translatable(PING_KEY, ping);
            int w = Compat.textWidth(font, label);
            int pingLeft = pingRight - w;
            if (pingLeft > contentX + ICON_BAND) {
                Compat.uiText(gfx, font, label, pingLeft, contentY + 1, pingColor(ping), true);
                layout.place(RowExtrasLayout.PING, pingLeft, contentY, w, 9);
                anchorLeft = pingLeft;
            }
        }

        String country = ping >= 0L ? countryFor(data) : null;
        if (country != null) {
            ResourceLocation sprite = flagSprite(country);
            int flagX = anchorLeft - GAP - FLAG_W;
            if (sprite != null && flagX > contentX + ICON_BAND) {
                Compat.uiSprite(gfx, sprite, flagX, contentY - 1, FLAG_W, FLAG_H, 0xFFFFFFFF);
                layout.place(RowExtrasLayout.FLAG, flagX, contentY - 1, FLAG_W, FLAG_H);
            }
        }

        if (country != null && layout.hit(mouseX, mouseY) == RowExtrasLayout.FLAG) {
            Compat.uiTooltip(gfx, font, flagTooltip(country), mouseX, mouseY);
        }
    }

    private static long pingMillis(ServerData data) {
        if (!data.pinged || data.ping < 0L) {
            return -1L;
        }
        return data.ping;
    }

    public static int pingColor(long ping) {
        if (ping < 0L) {
            return RED;
        }
        if (ping < 80L) {
            return GREEN;
        }
        return ping < 150L ? YELLOW : RED;
    }

    public static ResourceLocation flagSprite(String country) {
        if (country == null || country.length() != 2) {
            return null;
        }
        String upper = country.toUpperCase(Locale.ROOT);
        if (NO_FLAG.contains(upper)) {
            return null;
        }
        return Compat.id("espectral-menu", "flags/" + country.toLowerCase(Locale.ROOT));
    }

    private static Component flagTooltip(String country) {
        return Compat.append(
                Compat.append(
                        Compat.append(
                                Compat.append(
                                        Compat.translatable(COUNTRY_KEY_PREFIX + country.toLowerCase(Locale.ROOT), country),
                                        Compat.literal("\n")),
                                Compat.styled(Compat.translatable(ATTRIBUTION_KEY), ChatFormatting.DARK_GRAY)),
                        Compat.literal("\n")),
                Compat.styled(Compat.literal(ATTRIBUTION_URL), ChatFormatting.DARK_GRAY));
    }

    public static String countryFor(ServerData data) {
        if (data == null || data.isLan()) {
            return null;
        }
        GeoIp.start();
        if (!GeoIp.ready()) {
            return null;
        }
        String serverIp = data.ip;
        if (serverIp == null || serverIp.isEmpty()) {
            return null;
        }
        String cached = COUNTRY.get(serverIp);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        InetAddress address = ServerAddresses.forServerIp(serverIp);
        if (address == null) {
            return null;
        }
        String country = GeoIp.country(address);
        if (COUNTRY.size() > COUNTRY_CACHE_MAX) {
            COUNTRY.clear();
        }
        COUNTRY.put(serverIp, country == null ? "" : country);
        return country;
    }
}
