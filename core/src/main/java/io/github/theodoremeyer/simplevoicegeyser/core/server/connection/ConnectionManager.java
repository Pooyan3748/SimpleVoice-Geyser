package io.github.theodoremeyer.simplevoicegeyser.core.server.connection;

import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.core.audio.AudioSessionNegotiation;
import io.github.theodoremeyer.simplevoicegeyser.core.server.connection.compatibility.ClientIdentity;
import org.eclipse.jetty.websocket.api.Session;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Owns connection identities. Never do voice or network work while holding the registry lock. */
public final class ConnectionManager {
    private final Map<UUID, SvgConnection> connections = new ConcurrentHashMap<>();
    private boolean stopping;

    /** Create an empty, accepting registry. */
    public ConnectionManager() {}

    /**
     * Replace any previous voice connection.
     * @param session open web socket
     * @param player owning login
     * @param negotiation audio protocol state
     * @param identity accepted client identity
     * @return registered session awaiting authentication
     */
    public SvgConnection connect(Session session, SvgPlayer player, AudioSessionNegotiation negotiation,
                                 ClientIdentity identity) {
        return connect(session, player, negotiation, identity, new Outbound(session));
    }

    /**
     * Replace a session using its existing serialized output.
     * @param session open web socket
     * @param player owning login
     * @param negotiation audio protocol state
     * @param identity accepted client identity
     * @param out socket writer
     * @return registered session awaiting authentication
     */
    public SvgConnection connect(Session session, SvgPlayer player, AudioSessionNegotiation negotiation,
                                 ClientIdentity identity, Outbound out) {
        SvgConnection fresh = new SvgConnection(session, player, negotiation, identity, out);
        SvgConnection old;
        synchronized (this) {
            if (stopping || !session.isOpen() || !player.isOnline()) {
                throw new IllegalStateException("Player or websocket is no longer available");
            }
            old = connections.put(fresh.getUuid(), fresh);
        }
        if (old != null) {
            old.suspendVoice();
            old.disconnect(ConnectionStates.DisconnectCodes.REPLACED.getCode(), "Replaced by new session");
        }
        return fresh;
    }

    /**
     * Look up the current session.
     * @param uuid account identifier
     * @return session or null
     */
    public SvgConnection get(UUID uuid) { return connections.get(uuid); }

    /**
     * Disconnect only the matching session.
     * @param uuid account identifier
     * @param code close status
     * @param reason explanation for the client
     */
    public void disconnect(UUID uuid, int code, String reason) {
        disconnect(get(uuid), code, reason);
    }

    /**
     * Disconnect only the matching session.
     * @param expected session observed by the caller
     * @param code close status
     * @param reason explanation for the client
     */
    public void disconnect(SvgConnection expected, int code, String reason) {
        if (expected != null && connections.get(expected.getUuid()) == expected) {
            expected.disconnect(code, reason);
        }
    }

    /**
     * Remove a closed session without touching its successor.
     * @param connection session to remove
     */
    public void remove(SvgConnection connection) {
        if (connection != null) connections.remove(connection.getUuid(), connection);
    }

    /** Close sessions bound to the stopped voice server. */
    public void voiceStopped() {
        for (SvgConnection connection : List.copyOf(connections.values())) {
            connection.disconnect(1001, "Voice server stopped");
        }
    }

    /** Stop accepting connections and close every session. */
    public void disconnectAll() {
        List<SvgConnection> removed;
        synchronized (this) {
            stopping = true;
            removed = List.copyOf(connections.values());
            connections.clear();
        }
        for (SvgConnection connection : removed) {
            try {
                connection.suspendVoice();
                connection.disconnect(1001, "Server shutting down");
            } catch (RuntimeException e) {
                SvgCore.getLogger().error("Connection shutdown failed for " + connection.getUuid(), e);
            }
        }
        SvgCore.getLogger().info("[ConnectionManager] Disconnected all clients");
    }
}
