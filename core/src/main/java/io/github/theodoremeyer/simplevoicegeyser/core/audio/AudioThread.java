package io.github.theodoremeyer.simplevoicegeyser.core.audio;

import java.util.concurrent.*;

/** Ordered downlink processing. Drop excess live audio instead of accumulating an unbounded delay. */
public final class AudioThread {
    private static volatile AudioThread instance;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(512), runnable -> {
                Thread thread = new Thread(runnable, "SVG-Audio");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());

    /** Install the ordered downlink worker for this server. */
    public AudioThread() { instance = this; }
    /** Discard waiting frames and stop the worker. */
    public static void shutdown() {
        AudioThread current = instance;
        if (current != null) current.executor.shutdownNow();
    }
    /**
     * Get this server’s downlink executor.
     * @return the bounded executor
     */
    public ExecutorService getExecutor() { return executor; }
    /**
     * Submit one frame while the audio worker is live.
     * @param runnable frame processor
     */
    public static void execute(Runnable runnable) {
        AudioThread current = instance;
        if (current != null) current.executor.execute(runnable);
    }
}
