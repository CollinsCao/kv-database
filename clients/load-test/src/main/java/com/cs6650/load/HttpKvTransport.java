package com.cs6650.load;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.WriteRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * KvTransport over JDK java.net.http, one shared HttpClient so connections are kept alive and reused.
 *
 * Timeout trap: HttpRequest.timeout only bounds the wait for the response headers; a server that
 * sends headers and then stalls the body would hang the worker. Each request therefore also waits
 * on a copy of its future with orTimeout, which bounds the complete response, body included, and
 * on timeout the original future is cancelled, which aborts the exchange and closes the connection.
 */
public final class HttpKvTransport implements KvTransport {

    private static final ObjectMapper JSON = ProtocolJson.mapper();

    private final HttpClient client;
    private final Duration timeout;

    public HttpKvTransport(Duration timeout) {
        this.timeout = timeout;
        // HTTP/1.1 explicitly: the default HTTP/2 setting tries an h2c upgrade on plain http,
        // which adds an extra negotiation to the first request on each connection
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
    }

    @Override
    public HttpOutcome put(URI origin, String key, String value) {
        String body;
        try {
            body = JSON.writeValueAsString(new WriteRequest(key, value));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize a write request", e);
        }
        HttpRequest request = HttpRequest.newBuilder(origin.resolve("/kv"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return send(request);
    }

    @Override
    public HttpOutcome get(URI origin, String key) {
        URI uri = origin.resolve("/kv?key=" + URLEncoder.encode(key, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
        return send(request);
    }

    private HttpOutcome send(HttpRequest request) {
        CompletableFuture<HttpResponse<String>> pending =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            // The timeout goes on a copy. orTimeout completes the future it is called on, so applied to
            // `pending` it would mark the exchange done without aborting it, and cancel would then be a no-op.
            HttpResponse<String> response = pending.copy().orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).join();
            return HttpOutcome.response(response.statusCode(), response.body());
        } catch (CompletionException e) {
            // Still pending after a timeout, so this aborts the exchange and closes its connection
            pending.cancel(true);
            return classify(e.getCause() == null ? e : e.getCause());
        }
    }

    // TimeoutException: orTimeout fired. HttpTimeoutException: connect or header timeout.
    // Anything else (connection refused or reset, other I/O errors) is a transport failure.
    private static HttpOutcome classify(Throwable cause) {
        String detail = cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
            return HttpOutcome.timeout(detail);
        }
        return HttpOutcome.transport(detail);
    }
}
