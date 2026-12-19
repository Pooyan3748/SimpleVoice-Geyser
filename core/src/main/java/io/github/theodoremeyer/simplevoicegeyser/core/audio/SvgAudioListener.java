package io.github.theodoremeyer.simplevoicegeyser.core.audio;

import io.github.theodoremeyer.simplevoicegeyser.core.server.connection.Outbound;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiolistener.PlayerAudioListener;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import org.eclipse.jetty.websocket.api.Session;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The Class Sending Audio to Client
 */
public final class SvgAudioListener {

    private final UUID listenerId;
    private final VoicechatServerApi serverApi;
    private final OpusDecoder decoder;
    private final Object decoderLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private long packetReceivedCount = 0;
    private long packetDecodeFailedCount = 0;
    private long packetSentCount = 0;
    private long packetSendFailedCount = 0;
    private long packetSentByteCount = 0;
    private long packetSentStereoSampleCount = 0;
    private long packetMalformedStereoFrameCount = 0;
    private long packetClosedDropCount = 0;
    private long attenuationAppliedCount = 0;
    private long attenuationBypassIneligibleGroupCount = 0;
    private long attenuationBypassNoSourceCount = 0;
    private long attenuationBypassNoDistanceCount = 0;
    private long pannedCount = 0;
    private long panBypassNoYawCount = 0;
    private long panBypassNoSourceCount = 0;
    private long decodedSampleCount = 0;
    private long packetSentLegacyCount = 0;
    private long packetSentSvgV2Count = 0;

    private final Session session;
    private final Outbound out;
    private final float defaultRange;
    private final AudioSessionNegotiation negotiation;
    private final AudioByteCompiler audioByteCompiler;
    private PlayerAudioListener registeredListener;

    /**
     * Create a listener
     * @param listenerId player ID
     * @param session session to send to
     * @param serverApi SVC api
     * @param negotiation the negotiation
     */
    public SvgAudioListener(UUID listenerId, Session session, VoicechatServerApi serverApi, AudioSessionNegotiation negotiation) {
        this(listenerId, session, serverApi, negotiation, new Outbound(session));
    }

    /**
     * Share one writer with control packets.
     * @param listenerId account identifier
     * @param session receiving socket
     * @param serverApi active voice server
     * @param negotiation audio protocol state
     * @param out socket writer
     */
    public SvgAudioListener(UUID listenerId, Session session, VoicechatServerApi serverApi,
                            AudioSessionNegotiation negotiation, Outbound out) {
        this.out = out;
        this.defaultRange = (float) serverApi.getVoiceChatDistance();
        this.listenerId = listenerId;
        this.session = session;
        this.serverApi = serverApi;
        this.negotiation = negotiation;
        this.audioByteCompiler = SvgCore.getAudioByteCompiler();
        decoder = serverApi.createDecoder();
    }

    /**
     * What to do with received audio
     * @param soundPacket received packet
     */
    public void onAudioReceived(SoundPacket soundPacket) {
        if (closed.get() || !session.isOpen()) return;
        // SVC owns the packet. Copy everything that leaves this callback before it returns.
        byte[] payload = soundPacket.getOpusEncodedData();
        if (payload == null) return;
        byte[] opusData = payload.clone();
        long sequence = soundPacket.getSequenceNumber();
        AudioPosition receiverPosition = position(listenerId);
        SpatialContext context = spatial(soundPacket);
        AudioThread.execute(() -> {
            packetReceivedCount++;
            if (closed.get() || !session.isOpen()) {
                packetClosedDropCount++;
                return;
            }
            try {
                float distanceGain = computeDistanceGain(receiverPosition, context);
                float pan = computePan(receiverPosition, context);
                if (Math.abs(pan) > 0.001f) {
                    pannedCount++;
                }

                AudioTransportMode transportMode = negotiation == null
                        ? AudioTransportMode.LEGACY
                        : negotiation.getSelectedMode();

                byte[] bytes;
                if (transportMode == AudioTransportMode.SVG_V2) {
                    byte flags = 0;
                    if (context.staticPacket) {
                        flags |= AudioByteCompiler.FLAG_STATIC_PACKET;
                    }
                    if (distanceGain < 0.999f) {
                        flags |= AudioByteCompiler.FLAG_DISTANCE_ATTENUATED;
                        attenuationAppliedCount++;
                    }
                    if (Math.abs(pan) > 0.001f) {
                        flags |= AudioByteCompiler.FLAG_HAS_PAN;
                    }
                    bytes = audioByteCompiler.compileSvgV2Opus(
                            sequence,
                            pan,
                            distanceGain,
                            flags,
                            opusData
                    );
                    packetSentSvgV2Count++;
                } else {
                    short[] pcm;
                    synchronized (decoderLock) {
                        if (closed.get()) {
                            packetClosedDropCount++;
                            return;
                        }
                        pcm = decoder.decode(opusData);
                    }
                    if (pcm == null || pcm.length == 0) {
                        packetDecodeFailedCount++;
                        SvgCore.getLogger().debug("AudioListener: Decoded empty PCM packet for " + listenerId);
                        return;
                    }
                    decodedSampleCount += pcm.length;

                    if (distanceGain < 0.999f) {
                        applyGain(pcm, distanceGain);
                        attenuationAppliedCount++;
                    }
                    short[] stereoPcm = toStereoPcm(pcm, pan);
                    bytes = audioByteCompiler.compileLegacyStereoPcm(stereoPcm);
                    packetSentStereoSampleCount += stereoPcm.length;
                    packetSentLegacyCount++;
                    if (bytes.length % 4 != 0) {
                        packetMalformedStereoFrameCount++;
                    }
                }

                if (!session.isOpen()) {
                    packetClosedDropCount++;
                    return;
                }

                packetSentByteCount += bytes.length;
                if (closed.get() || !out.audio(bytes)) {
                    packetSendFailedCount++;
                    return;
                }
                packetSentCount++;
            } catch (Exception e) {
                packetSendFailedCount++;
                SvgCore.getLogger().debug("AudioListener: Error sending audio to client " + listenerId, e);
            } finally {
                logStatsIfNeeded();
            }
        });
    }

    private void logStatsIfNeeded() {
        if (packetReceivedCount % 200 != 0) {
            return;
        }
        SvgCore.getLogger().debug(
                "AudioListener: stats uuid=" + listenerId
                        + " recv=" + packetReceivedCount
                        + " decodeFail=" + packetDecodeFailedCount
                        + " sent=" + packetSentCount
                        + " sendFail=" + packetSendFailedCount
                        + " sentBytes=" + packetSentByteCount
                        + " malformedStereo=" + packetMalformedStereoFrameCount
                        + " droppedClosed=" + packetClosedDropCount
                        + " attenuated=" + attenuationAppliedCount
                        + " bypassGroup=" + attenuationBypassIneligibleGroupCount
                        + " bypassNoSource=" + attenuationBypassNoSourceCount
                        + " bypassNoDistance=" + attenuationBypassNoDistanceCount
                        + " panned=" + pannedCount
                        + " panBypassNoYaw=" + panBypassNoYawCount
                        + " panBypassNoSource=" + panBypassNoSourceCount
                        + " sentLegacy=" + packetSentLegacyCount
                        + " sentSvgV2=" + packetSentSvgV2Count
                        + " fallbackCount=" + (negotiation == null ? 0 : negotiation.getFallbackCount())
                        + " avgWireBytes=" + (packetSentCount == 0 ? 0 : (packetSentByteCount / packetSentCount))
                        + " avgStereoSamples=" + (packetSentCount == 0 ? 0 : (packetSentStereoSampleCount / packetSentCount))
                        + " avgSamples=" + (packetSentCount == 0 ? 0 : (decodedSampleCount / packetSentCount))
        );
    }

    private float computeDistanceGain(AudioPosition receiverPosition, SpatialContext context) {
        if (context.staticPacket) {
            return 1.0f;
        }

        if (receiverPosition != null && receiverPosition.bypassDistance()) {
            attenuationBypassIneligibleGroupCount++;
            return 1.0f;
        }

        if (receiverPosition == null) {
            attenuationBypassNoSourceCount++;
            return 1.0f;
        }
        Position sourcePosition = context.sourcePosition;
        float maxDistance = context.maxDistance;
        String packetType = context.packetType;

        if (sourcePosition == null) {
            attenuationBypassNoSourceCount++;
            return 1.0f;
        }
        if (maxDistance <= 0.0f) {
            attenuationBypassNoDistanceCount++;
            return 1.0f;
        }

        double dx = sourcePosition.getX() - receiverPosition.getX();
        double dy = sourcePosition.getY() - receiverPosition.getY();
        double dz = sourcePosition.getZ() - receiverPosition.getZ();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);

        if (distance > maxDistance) {
            if (packetReceivedCount % 200 == 0) {
                SvgCore.getLogger().debug(
                        "AudioListener: attenuation packet=" + packetType
                                + " distance=" + String.format(Locale.ROOT, "%.2f", distance)
                                + " maxDistance=" + String.format(Locale.ROOT, "%.2f", (double) maxDistance)
                                + " gain=0.000"
                );
            }
            return 0.0f;
        }

        float normalized = (float) Math.max(0.0D, Math.min(1.0D, distance / maxDistance));
        float edgeStart = 0.97f;
        float gain;
        if (normalized >= edgeStart) {
            float edgeNormalized = (normalized - edgeStart) / (1.0f - edgeStart);
            gain = Math.max(0.0f, 1.0f - edgeNormalized);
        } else {
            gain = (float) Math.pow(Math.cos(normalized * (Math.PI / 2.0D)), 2.0D);
        }
        if (packetReceivedCount % 200 == 0) {
            SvgCore.getLogger().debug(
                    "AudioListener: attenuation packet=" + packetType
                            + " distance=" + String.format(Locale.ROOT, "%.2f", distance)
                            + " maxDistance=" + String.format(Locale.ROOT, "%.2f", (double) maxDistance)
                            + " gain=" + String.format(Locale.ROOT, "%.3f", gain)
            );
        }
        return gain;
    }

    private float computePan(AudioPosition receiverPosition, SpatialContext context) {
        if (receiverPosition == null) {
            panBypassNoSourceCount++;
            return 0.0f;
        }
        if (context.staticPacket || context.sourcePosition == null) {
            panBypassNoSourceCount++;
            return 0.0f;
        }
        double yaw = receiverPosition.yaw();
        if (!Double.isFinite(yaw)) {
            panBypassNoYawCount++;
            return 0.0f;
        }

        double dx = context.sourcePosition.getX() - receiverPosition.getX();
        double dz = context.sourcePosition.getZ() - receiverPosition.getZ();
        double horizontalLength = Math.sqrt(dx * dx + dz * dz);
        if (horizontalLength < 1.0E-6D) {
            return 0.0f;
        }

        double toSourceX = dx / horizontalLength;
        double toSourceZ = dz / horizontalLength;

        double yawRad = Math.toRadians(yaw);
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double rightX = -forwardZ;
        double rightZ = forwardX;
        float pan = (float) (toSourceX * rightX + toSourceZ * rightZ);
        pan = Math.max(-1.0f, Math.min(1.0f, pan));

        if (packetReceivedCount % 400 == 0) {
            SvgCore.getLogger().debug(
                    "AudioListener: pan packet=" + context.packetType
                            + " yaw=" + String.format(Locale.ROOT, "%.2f", yaw)
                            + " pan=" + String.format(Locale.ROOT, "%.3f", pan)
            );
        }
        return pan;
    }

    private static AudioPosition position(UUID id) {
        if (id == null) return null;
        var player = SvgCore.getPlayerManager().getPlayer(id);
        return player == null ? null : player.audioPosition();
    }

    private SpatialContext spatial(SoundPacket packet) {
        boolean fixed = packet instanceof StaticSoundPacket;
        float range = defaultRange;
        AudioPosition source = null;
        if (packet instanceof LocationalSoundPacket local) {
            Position point = local.getPosition();
            if (point != null) {
                source = new AudioPosition(point.getX(), point.getY(), point.getZ(), 0, false);
            }
            range = local.getDistance();
        } else if (packet instanceof EntitySoundPacket entity) {
            source = position(entity.getEntityUuid());
            range = entity.getDistance();
        }
        if (!fixed && source == null) source = position(packet.getSender());
        return new SpatialContext(source, range > 0 ? range : defaultRange,
                packet.getClass().getSimpleName(), fixed);
    }

    private short[] toStereoPcm(short[] monoPcm, float pan) {
        if (monoPcm == null || monoPcm.length == 0) {
            return new short[0];
        }

        float clampedPan = Math.max(-1.0f, Math.min(1.0f, pan));
        double panTheta = (clampedPan + 1.0D) * (Math.PI / 4.0D);
        float leftGain = (float) Math.cos(panTheta);
        float rightGain = (float) Math.sin(panTheta);

        short[] stereo = new short[monoPcm.length * 2];
        int outIndex = 0;
        for (short sample : monoPcm) {
            int left = Math.round(sample * leftGain);
            int right = Math.round(sample * rightGain);
            if (left > Short.MAX_VALUE) left = Short.MAX_VALUE;
            if (left < Short.MIN_VALUE) left = Short.MIN_VALUE;
            if (right > Short.MAX_VALUE) right = Short.MAX_VALUE;
            if (right < Short.MIN_VALUE) right = Short.MIN_VALUE;
            stereo[outIndex++] = (short) left;
            stereo[outIndex++] = (short) right;
        }
        return stereo;
    }

    private record SpatialContext(Position sourcePosition, float maxDistance, String packetType, boolean staticPacket) {
    }

    private void applyGain(short[] pcm, float gain) {
        if (gain >= 0.999f) {
            return;
        }
        if (gain <= 0.0f) {
            for (int i = 0; i < pcm.length; i++) {
                pcm[i] = 0;
            }
            return;
        }
        for (int i = 0; i < pcm.length; i++) {
            int sample = Math.round(pcm[i] * gain);
            if (sample > Short.MAX_VALUE) sample = Short.MAX_VALUE;
            if (sample < Short.MIN_VALUE) sample = Short.MIN_VALUE;
            pcm[i] = (short) sample;
        }
    }

    /**
     * Register the Listener with the SVC server API
     * @return success
     */
    public boolean registerListener() {
        PlayerAudioListener listener = serverApi.playerAudioListenerBuilder()
                .setPlayer(listenerId)
                .setPacketListener(this::onAudioReceived)
                .build();

        if (serverApi.registerAudioListener(listener)) {
            registeredListener = listener;
            SvgCore.getLogger().info("[VCBridge] Registered audio listener for: " + listenerId);
            return true;
        }

        SvgCore.getLogger().warning("[VCBridge] Failed to register audio listener for: " + listenerId);
        return false;
    }

    /**
     * Unregister the Listener from SVC
     */
    public void unRegister() {
        if (closed.getAndSet(true)) {
            return;
        }
        try {
            if (registeredListener != null) serverApi.unregisterAudioListener(registeredListener);
        } finally {
            registeredListener = null;
            synchronized (decoderLock) {
                decoder.close();
            }
        }
    }
}
