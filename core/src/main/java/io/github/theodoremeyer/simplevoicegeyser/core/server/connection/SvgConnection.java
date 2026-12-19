package io.github.theodoremeyer.simplevoicegeyser.core.server.connection;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import io.github.theodoremeyer.simplevoicegeyser.core.audio.AudioSessionNegotiation;
import io.github.theodoremeyer.simplevoicegeyser.core.audio.SvgAudioListener;
import io.github.theodoremeyer.simplevoicegeyser.core.audio.SvgAudioSender;
import io.github.theodoremeyer.simplevoicegeyser.core.server.connection.auth.AuthException;
import io.github.theodoremeyer.simplevoicegeyser.core.server.connection.compatibility.ClientIdentity;
import org.eclipse.jetty.websocket.api.Session;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Represents a single active websocket + voice connection.
 * <p>
 * This is the authoritative runtime state for a client.
 */
public final class SvgConnection {

    private final UUID uuid;
    private final Session session;
    private final SvgPlayer player;
    private volatile SvgAudioSender audioSender;
    private final Outbound out;
    private boolean suspended;
    private SvgAudioListener audioListener;
    private final AudioSessionNegotiation audioNegotiation;
    private final ClientIdentity clientIdentity;
    private volatile boolean authenticated;
    private volatile boolean closed;

    /**
     * Create a Connection
     * @param session associated Session
     * @param player associated player
     * @param audioNegotiation negotiation for audio
     * @param clientIdentity the Client's Identity
     */
    SvgConnection(
            Session session,
            SvgPlayer player,
            AudioSessionNegotiation audioNegotiation,
            ClientIdentity clientIdentity
    ) {
        this(session, player, audioNegotiation, clientIdentity, new Outbound(session));
    }

    SvgConnection(Session session, SvgPlayer player, AudioSessionNegotiation audioNegotiation,
                  ClientIdentity clientIdentity, Outbound out) {
        this.out = out;
        this.player = player;
        this.uuid = player.getUniqueId();
        this.session = session;
        this.audioNegotiation = audioNegotiation;
        this.clientIdentity = clientIdentity;
    }

    /**
     * Authenticate the session for the player
     * @throws AuthException exception if authentication fails
     */
    public synchronized void authenticate() throws AuthException {
        if (authenticated) {
            return;
        }

        if (closed || suspended || !session.isOpen() || !player.ownsPlayer() || !player.isOnline()
                || SvgCore.getConnectionManager().get(uuid) != this) {
            throw new AuthException("This login is no longer active");
        }
        VoicechatServerApi api = SvgCore.getBridge().getVcServerApi();
        if (api == null) {
            throw new AuthException("VoicechatServerApi is null");
        }

        VoicechatConnection connection = api.getConnectionOf(uuid);
        if (connection == null) {
            throw new AuthException("VoicechatConnection is null for: " + uuid);
        }

        if (connection.isInstalled()) {
            throw new AuthException("Player has Simple Voice Chat mod installed");
        }

        try {
            audioListener = new SvgAudioListener(uuid, session, api, audioNegotiation, out);
            if (!audioListener.registerListener()) throw new AuthException("Audio listener registration failed");
            audioSender = new SvgAudioSender(api, player,
                    () -> authenticated && SvgCore.getConnectionManager().get(uuid) == this);
            if (suspended) audioSender.unregister();
            if (!session.isOpen() || suspended || closed || !player.isOnline()
                    || SvgCore.getConnectionManager().get(uuid) != this) {
                throw new AuthException("Player left during voice setup");
            }
            authenticated = true;
        } catch (RuntimeException | LinkageError failure) {
            suspendVoice();
            throw failure;
        }

        SvgCore.getLogger().debug(
                "SvgConnection: Authenticated connection: "
                        + uuid
                        + " client="
                        + clientIdentity.toLogString()
        );
    }

    /**
     * Disconnect the SvgConnection from SVC and the session
     * @param code close code
     * @param reason close reason
     */
    public void disconnect(int code, String reason) {
        synchronized (this) {
            if (closed) return;
            closed = true;
            authenticated = false;
        }
        try {
            out.close(code, reason);
        } finally {
            // Release before removing the mapping. A replacement can also finish
            // this cleanup synchronously on the owner before it registers.
            player.execute(() -> {
                suspendVoice();
                if (SvgCore.getConnectionManager().get(uuid) == this) {
                    SvgCore.getConnectionManager().remove(this);
                    player.sendMessage(SvgCore.getPrefix() + "Audio Disconnected");
                }
            }, () -> {
                suspendVoice();
                SvgCore.getConnectionManager().remove(this);
            });
        }
    }

    /** Stop microphone and listener immediately, even when a proxy keeps the socket open. */
    public synchronized void suspendVoice() {
        if (suspended) return;
        suspended = true;
        authenticated = false;
        if (audioSender != null) {
            try { audioSender.unregister(); }
            catch (RuntimeException failure) { SvgCore.getLogger().error("Voice sender cleanup failed", failure); }
        }
        if (audioListener != null) {
            try { audioListener.unRegister(); }
            catch (RuntimeException failure) { SvgCore.getLogger().error("Voice listener cleanup failed", failure); }
        }
    }

    /**
     * Send a control frame in the same order as the audio stream.
     * @param json message to serialize
     */
    public void sendJson(JSONObject json) {
        if (!closed) out.text(json.toString());
    }

    /**
     * Send a message to the client
     * @param type message type
     * @param message message content
     * @param fatal whether the message is fatal
     */
    public void sendMessage(ConnectionStates.MessageType type, String message, boolean fatal) {
        JSONObject json = new JSONObject();
        json.put("type", type.getJsonString());
        json.put("message", message);
        json.put("fatal", fatal);
        sendJson(json);
    }

    /**
     * Send an error to the client
     * @param message error message
     * @param fatal whether the error is fatal
     */
    public void sendError(String message, boolean fatal) {
        sendMessage(ConnectionStates.MessageType.ERROR, message, fatal);
    }

    /**
     * Send a status message
     * @param message message to send
     */
    public void sendStatus(String message) {
        sendMessage(ConnectionStates.MessageType.STATUS, message, false);
    }

    /**
     * Send a Chat Message to the client
     * @param message chat message
     */
    public void sendChat(String message) {
        sendMessage(ConnectionStates.MessageType.CHAT, message, false);
    }

    /**
     * Send a fatal message to the client
     * @param message fatal message
     * @param closeCode close code
     * @param closeReason close reason
     */
    public void sendFatal(String message, int closeCode, String closeReason) {
        sendError(message, true);
        disconnect(closeCode, closeReason);
    }

    /**
     * Get the Associated player's UUID
     * @return Uuid
     */
    public UUID getUuid() {
        return uuid;
    }

    /**
     * Get the associated player
     * @return SvgPlayer
     */
    public SvgPlayer getPlayer() {
        return player;
    }

    /**
     * Check if the Connection has authenticated yet
     * @return if it has authenticated
     */
    public boolean isAuthenticated() {
        return authenticated;
    }

    /**
     * Check to see if the connection has closed
     * @return is closed
     */
    public boolean isClosed() {
        return closed;
    }

    /**
     * Get the AudioSender that this Connection handles
     * @return AudioSender
     */
    public SvgAudioSender getAudioSender() {
        return audioSender;
    }

    /**
     * Get the Client's Identity
     * <p>
     * May be removed, and is unused
     * @return ClientIdentity
     */
    public ClientIdentity getClientIdentity() {
        return clientIdentity;
    }
}
