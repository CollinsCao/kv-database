package com.cs6650.load;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Runs against an in-process server on the loopback interface; no cluster or external network. */
class HttpKvTransportTest {

    private HttpServer server;
    private ExecutorService serverThreads;
    private URI origin;

    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private final Set<Integer> clientPorts = ConcurrentHashMap.newKeySet();
    private final CountDownLatch connectionAborted = new CountDownLatch(1);

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverThreads = Executors.newCachedThreadPool();
        server.setExecutor(serverThreads);
        server.createContext("/kv", exchange -> {
            clientPorts.add(exchange.getRemoteAddress().getPort());
            lastMethod.set(exchange.getRequestMethod());
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String query = exchange.getRequestURI().getQuery();
            if (query != null && query.contains("missing")) {
                respond(exchange, 404, "{\"error\":\"NOT_FOUND\",\"message\":\"Key not found\"}");
            } else if (query != null && query.contains("down")) {
                respond(exchange, 503, "{\"error\":\"DEPENDENCY_FAILURE\",\"message\":\"peer down\"}");
            } else if (query != null && query.contains("slow-body")) {
                // Headers now, then a byte every 50 ms for 3 s: HttpRequest.timeout alone would not
                // stop this. A write fails once the client has closed the connection, which is how
                // the server tells an aborted exchange from one the client silently left open.
                exchange.sendResponseHeaders(200, 0);
                OutputStream out = exchange.getResponseBody();
                try {
                    out.write('{');
                    out.flush();
                    for (int i = 0; i < 60; i++) {
                        sleep(50);
                        out.write(' ');
                        out.flush();
                    }
                } catch (IOException e) {
                    connectionAborted.countDown();
                } finally {
                    exchange.close();
                }
            } else if ("PUT".equals(exchange.getRequestMethod())) {
                respond(exchange, 201, "{\"ok\":true}");
            } else {
                respond(exchange, 200, "{\"ok\":true}");
            }
        });
        server.start();
        origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        serverThreads.shutdownNow();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void putSendsTheContractWriteRequest() {
        HttpOutcome outcome = new HttpKvTransport(Duration.ofSeconds(5)).put(origin, "hot-1", "r7");
        assertEquals(HttpOutcome.response(201, "{\"ok\":true}"), outcome);
        assertEquals("PUT", lastMethod.get());
        assertEquals("application/json", lastContentType.get());
        assertEquals("{\"key\":\"hot-1\",\"value\":\"r7\"}", lastBody.get());
    }

    @Test
    void getEncodesTheKeyInTheQuery() {
        HttpOutcome outcome = new HttpKvTransport(Duration.ofSeconds(5)).get(origin, "a b&c");
        assertEquals(200, outcome.status());
        assertEquals("GET", lastMethod.get());
        assertEquals("key=a+b%26c", lastQuery.get());
    }

    @Test
    void errorStatusesAreReturnedWithTheirBodies() {
        HttpKvTransport transport = new HttpKvTransport(Duration.ofSeconds(5));
        HttpOutcome missing = transport.get(origin, "missing");
        assertEquals(404, missing.status());
        assertEquals(HttpOutcome.Failure.NONE, missing.failure());
        assertEquals("NOT_FOUND", KvReplies.errorCode(missing.body()));
        HttpOutcome down = transport.get(origin, "down");
        assertEquals(503, down.status());
        assertEquals("DEPENDENCY_FAILURE", KvReplies.errorCode(down.body()));
    }

    /**
     * On JDK 17, the runtime in clients/load-test/Dockerfile, HttpRequest.timeout stops at the headers:
     * without orTimeout this request waits the full 3 s and returns the truncated body as a 200.
     * Newer JDKs (26 was checked) also time out the body, so this test only tells the two apart on 17.
     */
    @Test
    void slowBodyIsCutOffByTheCompleteResponseTimeout() {
        HttpKvTransport transport = new HttpKvTransport(Duration.ofMillis(300));
        long start = System.nanoTime();
        HttpOutcome outcome = transport.get(origin, "slow-body");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertEquals(HttpOutcome.Failure.TIMEOUT, outcome.failure(), () -> "got " + outcome);
        assertEquals(0, outcome.status());
        assertTrue(elapsedMs < 2_000, "returned after " + elapsedMs + " ms; the body stalls for 3000 ms");
    }

    /**
     * Returning TIMEOUT is not enough: the HTTP exchange itself must be aborted, or every timed-out
     * request leaves a connection open and keeps the server working on a request the client gave up.
     * The server sees the abort as a failed write well before its 3 s body would have finished.
     */
    @Test
    void timedOutRequestIsAbortedNotLeftOpen() throws InterruptedException {
        HttpOutcome outcome = new HttpKvTransport(Duration.ofMillis(300)).get(origin, "slow-body");
        assertEquals(HttpOutcome.Failure.TIMEOUT, outcome.failure(), () -> "got " + outcome);
        assertTrue(connectionAborted.await(1_500, TimeUnit.MILLISECONDS),
                "the server kept writing to an open connection after the client timed out");
    }

    @Test
    void refusedConnectionIsATransportFailure() throws IOException {
        // Find a free port, then close the socket so nothing listens on it.
        // (HttpServer.stop on a server that was never started leaves its socket listening.)
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        HttpOutcome outcome = new HttpKvTransport(Duration.ofSeconds(2)).get(URI.create("http://127.0.0.1:" + port), "k");
        assertEquals(HttpOutcome.Failure.TRANSPORT, outcome.failure(), () -> "got " + outcome);
        assertEquals(0, outcome.status());
        assertNotNull(outcome.detail());
    }

    @Test
    void sequentialRequestsReuseOneConnection() {
        HttpKvTransport transport = new HttpKvTransport(Duration.ofSeconds(5));
        for (int i = 0; i < 20; i++) {
            assertEquals(200, transport.get(origin, "k" + i).status());
        }
        assertEquals(1, clientPorts.size(), "persistent connection expected, saw client ports " + clientPorts);
    }
}
