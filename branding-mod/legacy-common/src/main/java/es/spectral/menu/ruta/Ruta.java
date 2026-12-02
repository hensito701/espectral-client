package es.spectral.menu.ruta;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import io.netty.util.AttributeKey;

import net.minecraft.client.Minecraft;

import es.spectral.menu.ClientConfig;
import es.spectral.menu.cosmetics.CosmeticsService;
import es.spectral.menu.cosmetics.GrantVerifier;

/**
 * Ruta Espectral, client state + routing decisions.
 */
public final class Ruta {

    public static final AttributeKey<RutaTarget> TARGET = AttributeKey.valueOf("espectral_ruta_target");

    public enum State {
        NONE,
        ROUTE,
        BLOCKED
    }

    public static final class Decision {
        public final State state;
        public final String key;
        public final String code;

        Decision(State state, String key, String code) {
            this.state = state;
            this.key = key;
            this.code = code;
        }
    }

    private static final Decision NONE = new Decision(State.NONE, null, null);

    private static final class Pending {
        final Decision decision;
        final long at;

        Pending(Decision decision, long at) {
            this.decision = decision;
            this.at = at;
        }
    }

    private static final long PENDING_TTL_MS = 5000L;
    private static final long FAILURE_TTL_MS = 20000L;
    private static final long PORT_CACHE_MS = 60000L;

    private static final ThreadLocal<Pending> PENDING = new ThreadLocal<>();
    private static final Map<String, Long> FAILURES = new ConcurrentHashMap<>();
    private static final Map<String, String> FAILURE_CODES = new ConcurrentHashMap<>();
    private static volatile int relayPort;
    private static volatile long relayPortCheckedAt;

    private Ruta() {}

    public static boolean isAvailable() {
        CosmeticsService.ensureStarted();
        CosmeticsService.Own own = CosmeticsService.own();
        if (own == null || own.uuid() == null) return false;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.getUser() != null && minecraft.getUser().getGameProfile() != null) {
            UUID selfId = minecraft.getUser().getGameProfile().getId();
            if (selfId != null && !own.uuid().equals(selfId)) {
                return false;
            }
        }
        GrantVerifier.Grant grant = own.grant();
        return grant != null && grant.hasFlag("mvp")
                && grant.expiresAt() * 1000L > System.currentTimeMillis();
    }

    public static String key(String serverAddress) {
        return RutaProtocol.normalize(serverAddress);
    }

    public static String keyOf(String host, int port) {
        return RutaProtocol.keyOf(host, port);
    }

    public static boolean isRouted(String serverAddress) {
        String key = RutaProtocol.normalize(serverAddress);
        if (key == null || !RutaProtocol.isEligible(key)) return false;
        return ClientConfig.getInstance().isRutaRouted(key);
    }

    public static void setRouted(String serverAddress, boolean routed) {
        String key = RutaProtocol.normalize(serverAddress);
        if (key == null) return;
        if (routed && !RutaProtocol.isEligible(key)) return;
        ClientConfig.getInstance().setRutaRouted(key, routed);
    }

    public static boolean isEligible(String serverAddress) {
        return RutaProtocol.isEligible(serverAddress);
    }

    public static boolean isRoutedThroughRelay(String serverAddress) {
        Decision decision = decide(serverAddress);
        return decision.state == State.ROUTE;
    }

    public static Decision decide(String serverAddress) {
        String key = RutaProtocol.normalize(serverAddress);
        if (key == null || !RutaProtocol.isEligible(key)) return NONE;
        if (!ClientConfig.getInstance().isRutaRouted(key)) return NONE;
        CosmeticsService.ensureStarted();
        if (!isAvailable()) {
            return new Decision(State.BLOCKED, key, blockCode());
        }
        return new Decision(State.ROUTE, key, null);
    }

    private static String blockCode() {
        CosmeticsService.Own own = CosmeticsService.own();
        GrantVerifier.Grant grant = own == null ? null : own.grant();
        if (grant == null) return "nogrant";
        if (!grant.hasFlag("mvp")) return "notmvp_local";
        return "expired";
    }

    public static void noteAddress(String host, int port) {
        String key = keyOf(host, port);
        if (key == null) {
            PENDING.remove();
            return;
        }
        Decision decision = decide(key);
        if (decision.state == State.NONE) {
            PENDING.remove();
            return;
        }
        PENDING.set(new Pending(decision, System.currentTimeMillis()));
    }

    public static void clearNote() {
        PENDING.remove();
    }

    public static Decision takePending() {
        Pending pending = PENDING.get();
        if (pending == null) return null;
        PENDING.remove();
        if (System.currentTimeMillis() - pending.at > PENDING_TTL_MS) return null;
        return pending.decision;
    }

    public static int relayPort() {
        long now = System.currentTimeMillis();
        int cached = relayPort;
        if (cached > 0 && now - relayPortCheckedAt < PORT_CACHE_MS) return cached;
        synchronized (Ruta.class) {
            now = System.currentTimeMillis();
            if (relayPort > 0 && now - relayPortCheckedAt < PORT_CACHE_MS) return relayPort;
            int port = probe(RutaProtocol.RELAY_PORT);
            if (port == 0) port = probe(RutaProtocol.RELAY_FALLBACK_PORT);
            relayPort = port;
            relayPortCheckedAt = now;
            return port;
        }
    }

    private static int probe(int port) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByName(RutaProtocol.RELAY_HOST), port),
                    RutaProtocol.CONNECT_TIMEOUT_MS);
            return port;
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
                // nothing to do
            }
        }
    }

    public static RutaTarget target(Decision decision, InetSocketAddress dest) {
        CosmeticsService.Own own = CosmeticsService.own();
        String grant = own != null ? own.grantJws() : null;
        String ip = dest.getAddress() != null
                ? dest.getAddress().getHostAddress().toLowerCase(Locale.ROOT)
                : dest.getHostString();
        return new RutaTarget(decision.key, ip, dest.getPort(), grant);
    }

    public static InetAddress relayAddress() throws IOException {
        return InetAddress.getByName(RutaProtocol.RELAY_HOST);
    }

    public static void recordFailure(String key, String code) {
        if (key == null) return;
        FAILURES.put(key, System.currentTimeMillis());
        FAILURE_CODES.put(key, code == null ? "proto" : code);
    }

    public static String recentFailure(String serverAddress) {
        String key = RutaProtocol.normalize(serverAddress);
        if (key == null) return null;
        Long at = FAILURES.get(key);
        if (at == null) return null;
        if (System.currentTimeMillis() - at > FAILURE_TTL_MS) {
            FAILURES.remove(key);
            FAILURE_CODES.remove(key);
            return null;
        }
        String code = FAILURE_CODES.get(key);
        return code == null ? "proto" : code;
    }

    public static void clearFailure(String serverAddress) {
        String key = RutaProtocol.normalize(serverAddress);
        if (key == null) return;
        FAILURES.remove(key);
        FAILURE_CODES.remove(key);
    }
}
