package es.spectral.menu.geoip;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.client.multiplayer.ServerAddress;

/**
 * Host -> resolved address, captured where vanilla performs DNS/SRV resolution
 * for status pings or connections.
 */
public final class ServerAddresses {

    private static final ConcurrentHashMap<String, InetAddress> BY_KEY = new ConcurrentHashMap<>();
    private static final int MAX_ENTRIES = 1024;

    private ServerAddresses() {}

    public static String key(String host, int port) {
        return host.toLowerCase(Locale.ROOT) + ':' + port;
    }

    public static void record(String host, int port, InetSocketAddress resolved) {
        if (resolved == null) {
            return;
        }
        record(host, port, resolved.getAddress());
    }

    public static void record(String host, int port, InetAddress address) {
        if (host == null || host.isEmpty() || address == null) {
            return;
        }
        if (BY_KEY.size() > MAX_ENTRIES) {
            BY_KEY.clear();
        }
        BY_KEY.put(key(host, port), address);
    }

    public static InetAddress forServerIp(String serverIp) {
        if (serverIp == null || serverIp.isEmpty()) {
            return null;
        }
        ServerAddress address;
        try {
            address = ServerAddress.parseString(serverIp);
        } catch (RuntimeException invalid) {
            return null;
        }
        if (address == null || address.getHost() == null || address.getHost().isEmpty()) {
            return null;
        }
        return BY_KEY.get(key(address.getHost(), address.getPort()));
    }
}
