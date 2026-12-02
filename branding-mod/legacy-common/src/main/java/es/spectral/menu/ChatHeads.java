package es.spectral.menu;

import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.resources.ResourceLocation;

/**
 * Owned/live ChatHeads state for MC 1.15.2 / 1.16.5.
 *
 * <p>Maps the first rendered line object ({@code FormattedCharSequence} in 1.16.5,
 * {@code Component} in 1.15.2) via an identity map to the sender's UUID,
 * resolved either from the chat packet's sender UUID (1.16.5) or from the live
 * tab list via {@link ChatPrefix#findSender}.
 */
public final class ChatHeads {

    public static final String FEATURE_ID = "chatheads";
    public static final int HEAD_SIZE = 8;
    public static final int GUTTER = 2;
    public static final int SHIFT = HEAD_SIZE + GUTTER;

    private static final int LINE_CAP = 4096;

    private static final Map<Object, UUID> LINES =
            Collections.synchronizedMap(new IdentityHashMap<>());

    /** Pending sender UUID for the message currently being added to ChatComponent. */
    private static final ThreadLocal<UUID> PENDING_SENDER = new ThreadLocal<>();

    private static volatile TabSnapshot tabSnapshot;

    private ChatHeads() {}

    public static void setPendingSender(UUID senderId) {
        if (senderId == null) PENDING_SENDER.remove();
        else PENDING_SENDER.set(senderId);
    }

    public static UUID takePendingSender() {
        UUID id = PENDING_SENDER.get();
        PENDING_SENDER.remove();
        return id;
    }

    public static UUID senderForText(String text) {
        if (text == null || text.isEmpty()) return null;
        if (!ClientConfig.getInstance().isFeatureEnabled(FEATURE_ID)
                && !ClientConfig.getInstance().isFeatureEnabled("badges")) {
            return null;
        }
        TabSnapshot snapshot = snapshot();
        if (snapshot == null) return null;
        int index = ChatPrefix.findSender(text, snapshot.names);
        return index < 0 ? null : snapshot.ids[index];
    }

    public static void mapFirstLine(UUID senderId, Object firstLine) {
        if (senderId == null || firstLine == null) return;
        if (!ClientConfig.getInstance().isFeatureEnabled(FEATURE_ID)) return;
        if (LINES.size() >= LINE_CAP) LINES.clear();
        LINES.put(firstLine, senderId);
    }

    public static void clearLineSenders() {
        LINES.clear();
    }

    public static void clear() {
        LINES.clear();
        PENDING_SENDER.remove();
        tabSnapshot = null;
    }

    public static ResourceLocation skinForContent(Object content) {
        if (content == null) return null;
        if (!ClientConfig.getInstance().isFeatureEnabled(FEATURE_ID)) return null;
        UUID senderId = LINES.get(content);
        if (senderId == null) return null;
        return resolveSkin(senderId);
    }

    private static TabSnapshot snapshot() {
        ClientPacketListener connection;
        Collection<PlayerInfo> players;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null) return null;
            connection = minecraft.getConnection();
            if (connection == null) return null;
            players = connection.getOnlinePlayers();
        } catch (RuntimeException e) {
            tabSnapshot = null;
            return null;
        }
        if (players == null) return null;
        TabSnapshot cached = tabSnapshot;
        if (cached != null && cached.matches(connection, players)) return cached;
        try {
            TabSnapshot rebuilt = TabSnapshot.of(connection, players);
            tabSnapshot = rebuilt;
            return rebuilt;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ResourceLocation resolveSkin(UUID senderId) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return null;
        try {
            ClientPacketListener connection = minecraft.getConnection();
            if (connection == null) return null;
            PlayerInfo info = connection.getPlayerInfo(senderId);
            if (info == null) return null;
            return info.getSkinLocation();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final class TabSnapshot {
        private final ClientPacketListener connection;
        private final PlayerInfo[] roster;
        private final String[] names;
        private final UUID[] ids;

        private TabSnapshot(ClientPacketListener connection, PlayerInfo[] roster, String[] names, UUID[] ids) {
            this.connection = connection;
            this.roster = roster;
            this.names = names;
            this.ids = ids;
        }

        private static TabSnapshot of(ClientPacketListener connection, Collection<PlayerInfo> players) {
            PlayerInfo[] roster = players.toArray(new PlayerInfo[0]);
            String[] names = new String[roster.length];
            UUID[] ids = new UUID[roster.length];
            int count = 0;
            for (PlayerInfo info : roster) {
                if (info == null) continue;
                String name;
                UUID id;
                try {
                    name = info.getProfile().getName();
                    id = info.getProfile().getId();
                } catch (RuntimeException e) {
                    continue;
                }
                if (name == null || name.isEmpty() || id == null) continue;
                names[count] = name;
                ids[count] = id;
                count++;
            }
            if (count != names.length) {
                String[] trimmedNames = new String[count];
                UUID[] trimmedIds = new UUID[count];
                System.arraycopy(names, 0, trimmedNames, 0, count);
                System.arraycopy(ids, 0, trimmedIds, 0, count);
                names = trimmedNames;
                ids = trimmedIds;
            }
            return new TabSnapshot(connection, roster, names, ids);
        }

        private boolean matches(ClientPacketListener connection, Collection<PlayerInfo> players) {
            if (this.connection != connection) return false;
            if (this.roster.length != players.size()) return false;
            int i = 0;
            for (PlayerInfo info : players) {
                if (info != this.roster[i]) return false;
                i++;
            }
            return true;
        }
    }
}
