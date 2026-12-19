package io.github.theodoremeyer.simplevoicegeyser.core.proxy;

import io.github.theodoremeyer.simplevoicegeyser.core.HttpRequests;
import io.github.theodoremeyer.simplevoicegeyser.core.SvgCore;
import org.json.JSONObject;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Calls the optional Velocity control endpoint without exposing password data. */
public final class ProxyControlClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final java.util.Map<Boolean, HttpRequests> clients = new java.util.HashMap<>();

    private ProxyControlClient() {}

    /** Cancel outstanding requests without waiting on region threads. */
    public static synchronized void shutdown() {
        clients.values().forEach(HttpRequests::stop);
        clients.clear();
    }

    private static synchronized HttpRequests getClient(boolean verifySsl) throws Exception {
        HttpRequests client = clients.get(verifySsl);
        if (client == null) {
            HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(TIMEOUT);
            if (!verifySsl) {
                TrustManager trustAll = new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                };
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, new TrustManager[] {trustAll}, new SecureRandom());
                builder.sslContext(sslContext);
            }
            client = new HttpRequests(builder.build());
            clients.put(verifySsl, client);
        }
        return client;
    }

    /**
     * Update a player's state on the optional Velocity proxy without blocking the caller.
     *
     * @param uuid the player's UUID
     * @param username the player's username
     * @param joined whether the player has joined or left the server
     * @return a future containing the reported state, or an unavailable state when the request fails
     */
    public static CompletableFuture<ProxyPlayerState> updatePlayerState(UUID uuid, String username, boolean joined) {
        var config = SvgCore.getConfig();
        if (!Boolean.TRUE.equals(config.PROXY_ENABLED.get())) {
            return CompletableFuture.completedFuture(ProxyPlayerState.unavailable());
        }

        String configuredUrl = config.PROXY_CONTROL_URL.get();
        if (configuredUrl == null || configuredUrl.isBlank()) {
            return CompletableFuture.completedFuture(ProxyPlayerState.unavailable());
        }

        JSONObject payload = new JSONObject();
        payload.put("uuid", uuid.toString());
        payload.put("username", username);
        payload.put("joined", joined);

        try {
            boolean verifySsl = !Boolean.FALSE.equals(config.PROXY_VERIFY_SSL.get());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(configuredUrl))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("X-SVG-Proxy-Secret", config.PROXY_SHARED_SECRET.get())
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                    .build();
            return getClient(verifySsl)
                    .send(request)
                    .handle((response, error) -> {
                        if (error != null) {
                            SvgCore.getLogger().debug("Proxy control request failed", error);
                            return ProxyPlayerState.unavailable();
                        }
                        if (response.statusCode() / 100 != 2) {
                            return ProxyPlayerState.unavailable();
                        }

                        try {
                            JSONObject result = new JSONObject(response.body());
                            return new ProxyPlayerState(
                                    result.optBoolean("passwordSet", false),
                                    result.optBoolean("changingServer", false)
                            );
                        } catch (Exception e) {
                            SvgCore.getLogger().debug("Proxy control response was invalid", e);
                            return ProxyPlayerState.unavailable();
                        }
                    });
        } catch (Exception e) {
            SvgCore.getLogger().debug("Proxy control request failed", e);
            return CompletableFuture.completedFuture(ProxyPlayerState.unavailable());
        }
    }
}
