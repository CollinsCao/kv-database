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

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/** Java 17 HTTP transport with bounded timeouts and no retries. */
@Component
public class HttpPeerTransport implements PeerTransport {
    private final HttpClient client;
    private final ObjectMapper mapper;

    public HttpPeerTransport() {
        this(HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build(), ProtocolJson.mapper());
    }

    HttpPeerTransport(HttpClient client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    @Override
    public void replicate(String origin, VersionedValue value) throws IOException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(origin + "/internal/replicate"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(value)))
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 204) {
                throw new IOException("Replica dependency returned HTTP " + response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Replica transport interrupted", e);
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
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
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
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Read transport interrupted", e);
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
