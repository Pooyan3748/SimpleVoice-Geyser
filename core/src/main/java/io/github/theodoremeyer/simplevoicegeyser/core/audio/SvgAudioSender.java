package io.github.theodoremeyer.simplevoicegeyser.core.audio;

import io.github.theodoremeyer.simplevoicegeyser.core.api.sender.SvgPlayer;
import java.util.concurrent.atomic.AtomicInteger;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiosender.AudioSender;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;

import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Audio Sender to send Clients Audio to server
 */
public final class SvgAudioSender {

    /**
     * The simple voice chat api
     */
    private final VoicechatServerApi serverApi;
    /**
     * The player's uuid that the audio sender is associated with
     */
    private final UUID playerUuid;
    private final SvgPlayer player;
    private final VoicechatConnection connection;
    private final java.util.function.BooleanSupplier active;
    private final AtomicInteger inFlight = new AtomicInteger();

    // SVC 2.6.x uses a shared HashMap for its audio senders. Permit concurrent
    // reads by independent regions, exclude our register/unregister operations.
    private static final java.util.concurrent.locks.ReentrantReadWriteLock REGISTRY =
            new java.util.concurrent.locks.ReentrantReadWriteLock();
    /**
     * The audio sender itself
     */
    private final AudioSender delegate;
    /**
     * Audio Encoder to encode the audio for svc
     */
    private final OpusEncoder encoder;
    /**
     * Single-threaded, bounded uplink queue. Both the PCM and raw-Opus paths run through it
     * so packet order is preserved and the websocket IO thread never blocks on encoding/sending.
     */
    private final ThreadPoolExecutor audioExecutor = new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8),
            runnable -> {
                Thread thread = new Thread(runnable, "SVG-Audio-Uplink");
                thread.setDaemon(true);
                return thread;
            }
    ) {
        @Override protected void terminated() {
            try { encoder.close(); }
            catch (RuntimeException error) { SvgCore.getLogger().error("Failed to close encoder", error); }
        }
    };
    /** Set before draining the uplink queue so encode/deliver stop using a closing encoder. */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * Create an uplink from the owning login thread.
     * @param serverApi active voice server
     * @param uuid account identifier
     */
    public SvgAudioSender(VoicechatServerApi serverApi, UUID uuid) {
        this(serverApi, java.util.Objects.requireNonNull(SvgCore.getPlayerManager().getPlayer(uuid)));
    }

    /**
     * Create an uplink from the owning login thread.
     * @param serverApi active voice server
     * @param player owning login
     */
    public SvgAudioSender(VoicechatServerApi serverApi, SvgPlayer player) {
        this(serverApi, player, () -> true);
    }

    /**
     * Bind microphone delivery to the login and web session that produced the frame.
     * @param serverApi active voice server
     * @param player owning login
     * @param active session liveness check
     */
    public SvgAudioSender(VoicechatServerApi serverApi, SvgPlayer player, java.util.function.BooleanSupplier active) {
        this.active = active;
        this.serverApi = serverApi;
        this.player = player;
        this.playerUuid = player.getUniqueId();
        if (!player.ownsPlayer()) throw new IllegalStateException("Audio sender created outside owner");
        this.connection = serverApi.getConnectionOf(playerUuid);
        if (connection == null) throw new IllegalStateException("No voice connection for " + playerUuid);
        this.delegate = serverApi.createAudioSender(connection);
        this.encoder = serverApi.createEncoder();
        boolean registered = false;
        try {
            if (REGISTRY.getReadHoldCount() != 0) throw new IllegalStateException("Reentrant audio registration");
            REGISTRY.writeLock().lock();
            try { registered = serverApi.registerAudioSender(delegate); }
            finally { REGISTRY.writeLock().unlock(); }
            if (!registered) throw new IllegalStateException("Cannot register audio sender for " + playerUuid);
            connection.setConnected(true);
            connection.setDisabled(false);
        } catch (RuntimeException | LinkageError failure) {
            if (registered) unregister();
            else audioExecutor.shutdownNow();
            throw failure;
        }
    }

    /**
     * Queues PCM16LE microphone audio to be Opus-encoded and sent to the player.
     * Used for clients that cannot encode Opus themselves (see {@link MicAudioFormat#PCM16LE}).
     * @param pcmData PCM16LE data to send
     */
    public void sendPcm16le(byte[] pcmData) {
        if (pcmData == null || closed.get()) {
            return;
        }

        SvgCore.getLogger().debug("AudioSender: received audio data from websocket!");

        byte[] frame = pcmData.clone();
        enqueue(() -> encodeAndSend(frame));
    }

    /**
     * Queues an already validated raw Opus packet to be sent directly to Simple Voice Chat.
     * Used for clients that encode Opus themselves (see {@link MicAudioFormat#OPUS}).
     * @param opusData raw Opus packet data
     */
    public void sendEncodedOpus(byte[] opusData) {
        if (opusData == null || opusData.length == 0 || closed.get()) {
            return;
        }

        byte[] packet = opusData.clone();
        enqueue(() -> deliver(packet));
    }

    /**
     * Hand a task to the uplink thread, dropping it if the queue is full.
     * @param task task to run
     */
    private void enqueue(Runnable task) {
        if (closed.get()) {
            return;
        }
        try {
            audioExecutor.execute(task);
        } catch (RejectedExecutionException e) {
            SvgCore.getLogger().debug("[AudioSender] Dropping queued audio frame for " + playerUuid);
        }
    }

    private void encodeAndSend(byte[] pcmData) {
        if (closed.get()) {
            return;
        }
        byte[] encoded;
        try {
            short[] pcmShorts = serverApi.getAudioConverter().bytesToShorts(pcmData);
            if (pcmShorts.length != 960) {
                SvgCore.getLogger().warning(
                        "[AudioSender] Invalid frame size: " + pcmShorts.length + " (expected 960)"
                );
                return;
            }

            encoded = encoder.encode(pcmShorts);
            if (encoded == null || encoded.length == 0) {
                SvgCore.getLogger().warning("[AudioSender] Encoder returned empty data for: " + playerUuid);
                return;
            }
        } catch (Exception e) {
            SvgCore.getLogger().debug("AudioSender: Encoding failed for " + playerUuid, e);
            return;
        }

        deliver(encoded);
    }

    private void deliver(byte[] opusPacket) {
        if (closed.get()) return;
        if (inFlight.incrementAndGet() > 8) {
            inFlight.decrementAndGet();
            return;
        }
        player.execute(() -> {
            try {
                if (closed.get()) return;
                REGISTRY.readLock().lock();
                try {
                    if (!closed.get() && active.getAsBoolean() && !delegate.send(opusPacket)) {
                        SvgCore.getLogger().debug("[AudioSender] SVC rejected audio for " + playerUuid);
                    }
                } finally {
                    endPacket();
                }
            } catch (RuntimeException e) {
                SvgCore.getLogger().debug("Failed to deliver audio for " + playerUuid, e);
            } finally {
                inFlight.decrementAndGet();
            }
        }, inFlight::decrementAndGet);
    }

    // A microphone event can cause a synchronous disconnect. Defer that
    // removal until the outermost send returns, never upgrade a read lock.
    private static final ThreadLocal<java.util.ArrayDeque<SvgAudioSender>> deferred = new ThreadLocal<>();

    private static void endPacket() {
        REGISTRY.readLock().unlock();
        var queue = deferred.get();
        if (queue == null || REGISTRY.getReadHoldCount() != 0) return;
        deferred.remove();
        for (SvgAudioSender sender : queue) sender.detach();
    }

    private void detach() {
        REGISTRY.writeLock().lock();
        try { serverApi.unregisterAudioSender(delegate); }
        finally { REGISTRY.writeLock().unlock(); }
    }

    /** Stop encoding and release the SVC sender exactly once. */
    public void unregister() {
        if (!closed.compareAndSet(false, true)) return;
        audioExecutor.shutdownNow();
        boolean owned = player.isOnline() && player.ownsPlayer();
        try {
            if (owned && REGISTRY.getReadHoldCount() == 0) {
                REGISTRY.readLock().lock();
                try { delegate.reset(); }
                finally { endPacket(); }
            }
        } finally {
            if (REGISTRY.getReadHoldCount() == 0) {
                detach();
            } else {
                if (deferred.get() == null) deferred.set(new java.util.ArrayDeque<>());
                deferred.get().addLast(this);
            }
            if (owned && player.isOnline()) connection.setConnected(false);
        }
    }
}
