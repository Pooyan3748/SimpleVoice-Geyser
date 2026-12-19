package io.github.theodoremeyer.simplevoicegeyser.core.server.connection;

import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WriteCallback;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/** Serializes text, voice, and close on one websocket. Never waits for socket I/O. */
public final class Outbound {
    private record End(int code, String reason) {}
    private final Session session;
    private final ArrayDeque<Object> queue = new ArrayDeque<>();
    private boolean writing;
    private boolean closing;

    /**
     * Create an ordered writer.
     * @param session socket to write to
     */
    public Outbound(Session session) { this.session = session; }

    /**
     * Queue a control frame.
     * @param text serialized message
     * @return whether accepted
     */
    public boolean text(String text) { return queue(text); }
    /**
     * Transfer ownership of an encoded frame.
     * @param data frame bytes
     * @return whether accepted
     */
    public boolean audio(byte[] data) { return queue(ByteBuffer.wrap(data)); }

    /**
     * Close after pending control messages.
     * @param code close status
     * @param reason close explanation
     */
    public void close(int code, String reason) {
        queue(new End(code, reason));
    }

    private boolean queue(Object item) {
        boolean accepted = true;
        synchronized (this) {
            if (closing || !session.isOpen()) return false;
            if (item instanceof ByteBuffer && queue.size() >= 8) return false;
            if (item instanceof End) {
                closing = true;
                queue.removeIf(ByteBuffer.class::isInstance);
            } else if (queue.size() >= 64) {
                closing = true;
                queue.clear();
                item = new End(4005, "Websocket backpressure");
                accepted = false;
            }
            if (writing) {
                queue.addLast(item);
                return accepted;
            }
            writing = true;
        }
        write(item);
        return accepted;
    }

    private final WriteCallback callback = new WriteCallback() {
        @Override public void writeSuccess() {
            Object next;
            synchronized (Outbound.this) {
                next = queue.pollFirst();
                if (next == null) writing = false;
            }
            if (next != null) write(next);
        }
        @Override public void writeFailed(Throwable error) {
            synchronized (Outbound.this) {
                closing = true;
                queue.clear();
            }
            if (session.isOpen()) session.close(4004, "Packet send failure", WriteCallback.NOOP);
        }
    };

    private void write(Object frame) {
        try {
            if (frame instanceof End end) session.close(end.code, end.reason, WriteCallback.NOOP);
            else if (frame instanceof String text) session.getRemote().sendString(text, callback);
            else session.getRemote().sendBytes((ByteBuffer) frame, callback);
        } catch (RuntimeException error) {
            callback.writeFailed(error);
        }
    }
}
