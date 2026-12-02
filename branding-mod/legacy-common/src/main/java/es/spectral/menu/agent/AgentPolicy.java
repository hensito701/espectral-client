package es.spectral.menu.agent;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.Connection;

/**
 * Where the agent may act, and why.
 */
public final class AgentPolicy {

    private static final Logger LOGGER = LogManager.getLogger("espectral-client");

    private static final List<String> DEFAULT_BLOCKED_HOSTS =
            Collections.unmodifiableList(Arrays.asList("uhce.top", "espectral.es"));

    private static final long RESOLVE_INTERVAL_MS = 5 * 60_000L;

    public enum Context {
        MENU,
        SINGLEPLAYER,
        REPLAY,
        LOCALHOST,
        ALLOWLISTED,
        ESPECTRAL,
        SERVER;

        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static volatile List<String> allowedServers = Collections.emptyList();
    private static volatile List<String> blockedHosts = DEFAULT_BLOCKED_HOSTS;
    private static volatile Set<String> blockedIps = Collections.emptySet();
    private static volatile boolean resolverStarted;
    private static volatile String lastServer;

    private AgentPolicy() {}

    public static void apply(JsonObject policy) {
        if (policy == null) return;
        List<String> allowed = stringList(policy.get("allowed_servers"));
        List<String> blocked = stringList(policy.get("blocked_hosts"));
        if (allowed != null) allowedServers = allowed;
        if (blocked != null && !blocked.isEmpty()) blockedHosts = blocked;
        startResolver();
    }

    private static List<String> stringList(JsonElement el) {
        if (el == null || !el.isJsonArray()) return null;
        JsonArray array = el.getAsJsonArray();
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                String v = item.getAsString().trim().toLowerCase(Locale.ROOT);
                if (!v.isEmpty()) out.add(v);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public static List<String> allowedServers() {
        return allowedServers;
    }

    public static List<String> blockedHosts() {
        return blockedHosts;
    }

    public static Set<String> blockedIps() {
        return blockedIps;
    }

    public static String lastServer() {
        return lastServer;
    }

    static void noteServer(String address) {
        if (address != null && !address.isEmpty()) lastServer = address;
    }

    static void noteServerFromArguments() {
        String commandLine = System.getProperty("sun.java.command");
        if (commandLine != null) latchFrom(commandLine.split(" "));
    }

    private static boolean latchFrom(String[] args) {
        if (args == null) return false;
        for (int i = 0; i < args.length - 1; i++) {
            if (("--quickPlayMultiplayer".equals(args[i]) || "--server".equals(args[i]))
                    && !args[i + 1].trim().isEmpty()) {
                noteServer(args[i + 1]);
                LOGGER.info("agent: launch target latched ({})", args[i + 1]);
                return true;
            }
        }
        return false;
    }

    static void clearLastServer() {
        lastServer = null;
    }

    public static synchronized void startResolver() {
        if (resolverStarted) return;
        resolverStarted = true;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() { resolveLoop(); }
        }, "espectral-agent-dns");
        thread.setDaemon(true);
        thread.start();
    }

    private static void resolveLoop() {
        while (true) {
            refreshBlockedIps();
            try {
                Thread.sleep(RESOLVE_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void refreshBlockedIps() {
        Set<String> next = new LinkedHashSet<>();
        for (String host : blockedHosts) {
            String bare = bareHost(host);
            if (bare == null) continue;
            try {
                for (InetAddress address : InetAddress.getAllByName(bare)) {
                    next.add(address.getHostAddress().toLowerCase(Locale.ROOT));
                }
            } catch (Exception e) {
                LOGGER.debug("agent: could not resolve blocked host {}: {}", bare, e.toString());
            }
        }
        blockedIps = Collections.unmodifiableSet(next);
    }

    public static Context classify(Minecraft minecraft) {
        if (minecraft == null) return Context.MENU;
        if (minecraft.hasSingleplayerServer() || minecraft.getSingleplayerServer() != null) {
            return Context.SINGLEPLAYER;
        }
        ServerData server = safeCurrentServer(minecraft);
        String remoteIp = remoteIp(minecraft);
        String address = server != null && server.ip != null && !server.ip.isEmpty()
                ? server.ip : remoteAddress(minecraft);
        if (address == null && remoteIp == null) return Context.MENU;
        noteServer(address != null ? address : remoteIp);
        return classify(address, remoteIp);
    }

    public static Context classify(String address, String remoteIp) {
        String host = bareHost(address);
        String portPart = portOf(address);
        String ip = normalizeIp(remoteIp);
        if (ip == null) ip = normalizeIp(host);

        if (host != null && isBlockedDomain(host)) return Context.ESPECTRAL;
        Set<String> ips = blockedIps;
        if (ip != null && ips.contains(ip)) return Context.ESPECTRAL;
        if (host != null && ips.contains(normalizeIp(host))) return Context.ESPECTRAL;

        String liveIp = normalizeIp(remoteIp);
        if (liveIp != null ? isLoopback(liveIp) : isLoopback(host)) return Context.LOCALHOST;
        if (host != null && isAllowlisted(host, portPart)) return Context.ALLOWLISTED;
        return Context.SERVER;
    }

    public static boolean isBlockedDomain(String host) {
        if (host == null) return false;
        String bare = bareHost(host);
        if (bare == null) return false;
        for (String blocked : blockedHosts) {
            String domain = bareHost(blocked);
            if (domain == null || domain.isEmpty()) continue;
            if (bare.equals(domain) || bare.endsWith("." + domain)) return true;
        }
        return false;
    }

    public static boolean isAllowlisted(String host, String port) {
        if (host == null) return false;
        String lowered = host.toLowerCase(Locale.ROOT);
        for (String entry : allowedServers()) {
            String entryHost = bareHost(entry);
            String entryPort = portOf(entry);
            if (entryHost == null) continue;
            if (!entryHost.equals(lowered)) continue;
            if (entryPort == null || entryPort.isEmpty() || entryPort.equals(port)) return true;
        }
        return false;
    }

    public static String bareHost(String address) {
        if (address == null) return null;
        String v = address.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty()) return null;
        int scheme = v.indexOf("://");
        if (scheme >= 0) v = v.substring(scheme + 3);
        int slash = v.indexOf('/');
        if (slash >= 0) v = v.substring(0, slash);
        if (v.startsWith("[")) {
            int close = v.indexOf(']');
            if (close > 0) return v.substring(1, close);
            return v.substring(1);
        }
        int colon = v.lastIndexOf(':');
        if (colon > 0 && v.indexOf(':') == colon) return v.substring(0, colon);
        return v;
    }

    public static String portOf(String address) {
        if (address == null) return null;
        String v = address.trim();
        int slash = v.indexOf('/');
        if (slash >= 0) v = v.substring(0, slash);
        if (v.startsWith("[")) {
            int close = v.indexOf(']');
            if (close > 0 && close + 1 < v.length() && v.charAt(close + 1) == ':') {
                return v.substring(close + 2);
            }
            return null;
        }
        int colon = v.lastIndexOf(':');
        if (colon > 0 && v.indexOf(':') == colon) return v.substring(colon + 1);
        return null;
    }

    private static String normalizeIp(String raw) {
        if (raw == null) return null;
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty()) return null;
        if (v.startsWith("::ffff:")) v = v.substring(7);
        return v;
    }

    static boolean isLoopback(String host) {
        if (host == null) return false;
        String h = normalizeIp(host);
        if (h == null) return false;
        if (h.equals("localhost") || h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        String[] parts = h.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) < '0' || part.charAt(i) > '9') return false;
            }
            if (Integer.parseInt(part) > 255) return false;
        }
        return Integer.parseInt(parts[0]) == 127;
    }

    private static ServerData safeCurrentServer(Minecraft minecraft) {
        try {
            return minecraft.getCurrentServer();
        } catch (Exception e) {
            return null;
        }
    }

    private static String remoteIp(Minecraft minecraft) {
        String address = remoteAddress(minecraft);
        String host = bareHost(address);
        return host != null && normalizeIp(host) != null && host.indexOf(' ') < 0 ? host : null;
    }

    private static String remoteAddress(Minecraft minecraft) {
        try {
            ClientPacketListener listener = minecraft.getConnection();
            if (listener == null) return null;
            Connection connection = listener.getConnection();
            if (connection == null) return null;
            SocketAddress remote = connection.getRemoteAddress();
            if (remote instanceof InetSocketAddress) {
                InetSocketAddress inet = (InetSocketAddress) remote;
                InetAddress addr = inet.getAddress();
                String host = addr != null ? addr.getHostAddress() : inet.getHostString();
                return host + ":" + inet.getPort();
            }
            return remote != null ? remote.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }
}
