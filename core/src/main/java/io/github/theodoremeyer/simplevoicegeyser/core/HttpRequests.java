package io.github.theodoremeyer.simplevoicegeyser.core;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Track one client's requests without holding a server thread during network I/O. */
public final class HttpRequests {
    private final Set<CompletableFuture<?>> pending = new HashSet<>();
    private final HttpClient client;
    private boolean closed;

    /**
     * Create a tracker with its own client.
     * @param client HTTP client with the configured TLS policy
     */
    public HttpRequests(HttpClient client) { this.client = client; }

    /**
     * Track the original future so shutdown can cancel the exchange.
     * @param request prepared request
     * @return the response including its text body
     */
    public synchronized CompletableFuture<HttpResponse<String>> send(HttpRequest request) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("HTTP client stopped"));
        var result = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        pending.add(result);
        result.whenComplete((response, failure) -> {
            synchronized (HttpRequests.this) { pending.remove(result); }
        });
        return result;
    }

    /** Cancel outstanding requests and release the JDK 21+ connection pool without waiting. */
    public void stop() {
        List<CompletableFuture<?>> cancel;
        synchronized (this) {
            if (closed) return;
            closed = true;
            cancel = List.copyOf(pending);
            pending.clear();
        }
        for (var request : cancel) request.cancel(true);
        if (Runtime.version().feature() >= 21) {
            try {
                HttpClient.class.getMethod("shutdownNow").invoke(client);
            } catch (ReflectiveOperationException error) {
                SvgCore.getLogger().error("Failed to shut down HTTP client", error);
            }
        }
    }
}
