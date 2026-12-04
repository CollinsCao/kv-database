package com.cs6650.ll;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Bounded-timeout HTTP transport; no retries (the assignment says not to retry). */
public class HttpPeerTransport implements PeerTransport {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    /** Must comfortably exceed the peer's 200 ms write delay. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    private final ObjectMapper mapper = ProtocolJson.mapper();

    @Override
    public void replicate(String peerUrl, VersionedValue value) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(peerUrl + "/internal/replicate"))
            .timeout(REQUEST_TIMEOUT)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(value)))
            .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 204) {
                throw new IOException("peer " + peerUrl + " returned HTTP " + response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while replicating to " + peerUrl, e);
        }
    }
}
