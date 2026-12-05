package com.cs6650.lf;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/** Java 17 HTTP transport with a complete-exchange deadline and no retries. */
@Component
public class HttpPeerTransport implements PeerTransport {
    static final Duration EXCHANGE_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient client;
    private final ObjectMapper mapper;
    private final Duration exchangeTimeout;

    public HttpPeerTransport() {
        this(HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build(), ProtocolJson.mapper(), EXCHANGE_TIMEOUT);
    }

    HttpPeerTransport(HttpClient client, ObjectMapper mapper) {
        this(client, mapper, EXCHANGE_TIMEOUT);
    }

    HttpPeerTransport(HttpClient client, ObjectMapper mapper, Duration exchangeTimeout) {
        this.client = client;
        this.mapper = mapper;
        this.exchangeTimeout = exchangeTimeout;
        if (exchangeTimeout.isZero() || exchangeTimeout.isNegative()) {
            throw new IllegalArgumentException("exchange timeout must be positive");
        }
    }

    private Duration exchangeTimeout() {
        return exchangeTimeout;
    }

    @Override
    public void replicate(String origin, VersionedValue value) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(origin + "/internal/replicate"))
            .timeout(EXCHANGE_TIMEOUT)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(value)))
            .build();
        HttpResponse<String> response = send(request, "Replica " + origin);
        if (response.statusCode() != 204) {
            throw new IOException("Replica dependency returned HTTP " + response.statusCode());
        }
    }

    @Override
    public Optional<VersionedValue> localRead(String origin, String key) throws IOException {
        return getVersion(origin + "/local_read?key=" + urlKey(key), key);
    }

    @Override
    public Optional<VersionedValue> publicRead(String origin, String key) throws IOException {
        return getVersion(origin + "/kv?key=" + urlKey(key), key);
    }

    private Optional<VersionedValue> getVersion(String url, String key) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(EXCHANGE_TIMEOUT)
            .GET()
            .build();
        HttpResponse<String> response = send(request, "Read " + url);
        if (response.statusCode() == 404) return Optional.empty();
        if (response.statusCode() != 200) {
            throw new IOException("Read dependency returned HTTP " + response.statusCode());
        }
        try {
            PeerValueReply reply = mapper.readValue(response.body(), PeerValueReply.class);
            if (!reply.key().equals(key)) {
                throw new IOException("Mismatched key in peer read response: expected " + key + " but got " + reply.key());
            }
            return Optional.of(new VersionedValue(reply.key(), reply.value(), reply.version(),
                reply.writer_id(), reply.operation_id()));
        } catch (RuntimeException e) {
            throw new IOException("Invalid peer read response", e);
        }
    }

    private HttpResponse<String> send(HttpRequest request, String operation) throws IOException {
        CompletableFuture<HttpResponse<String>> exchange =
            client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(exchangeTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            exchange.cancel(true);
            throw new IOException(operation + " did not complete within "
                + exchangeTimeout().toMillis() + " ms", e);
        } catch (InterruptedException e) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException(operation + " transport interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException(operation + " transport failed", cause);
        }
    }

    private static String urlKey(String key) {
        return URLEncoder.encode(key, StandardCharsets.UTF_8);
    }

    private record PeerValueReply(String key, String value, long version,
                                  String writer_id, String operation_id, String node_id) {
        PeerValueReply {
            if (node_id == null || node_id.isEmpty()) {
                throw new IllegalArgumentException("node_id is required");
            }
        }
    }
}
