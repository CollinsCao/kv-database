package com.cs6650.ll;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Bounded-timeout HTTP transport; no retries (the assignment says not to retry). */
public class HttpPeerTransport implements PeerTransport {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    /**
     * Deadline for the whole exchange: connect, send, response headers AND response body.
     * Must comfortably exceed the peer's 200 ms write delay.
     */
    static final Duration EXCHANGE_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    private final ObjectMapper mapper = ProtocolJson.mapper();
    private final Duration exchangeTimeout;

    public HttpPeerTransport() {
        this(EXCHANGE_TIMEOUT);
    }

    /** Package-private so tests can use a short deadline. */
    HttpPeerTransport(Duration exchangeTimeout) {
        this.exchangeTimeout = exchangeTimeout;
    }

    @Override
    public void replicate(String peerUrl, VersionedValue value) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(peerUrl + "/internal/replicate"))
            // On Java 17 this only bounds the wait for response headers, so it is not enough on its own.
            .timeout(exchangeTimeout)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(value)))
            .build();

        // sendAsync + get(timeout) bounds the complete exchange, including a body that never finishes.
        CompletableFuture<HttpResponse<String>> exchange =
            client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> response;
        try {
            response = exchange.get(exchangeTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            exchange.cancel(true);
            throw new IOException("peer " + peerUrl + " did not complete within " + exchangeTimeout.toMillis() + " ms", e);
        } catch (InterruptedException e) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while replicating to " + peerUrl, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException("replication to " + peerUrl + " failed", cause);
        }

        if (response.statusCode() != 204) {
            throw new IOException("peer " + peerUrl + " returned HTTP " + response.statusCode());
        }
    }
}
