package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cs6650.kv.VersionedValue;
import com.sun.net.httpserver.HttpServer;

/** Regression tests for bounding the complete peer HTTP exchange (headers and body). */
class HttpPeerTransportStallTest {
    private static final VersionedValue TUPLE = new VersionedValue("k", "v", 3, "n1", "op-1");
    private final CountDownLatch releaseStalledPeer = new CountDownLatch(1);
    private final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private HttpServer server;

    @BeforeEach
    void startStallingPeer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverThreads);
        server.createContext("/internal/replicate", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 1000);
            OutputStream body = exchange.getResponseBody();
            body.write(new byte[10]);
            body.flush();
            try { releaseStalledPeer.await(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopPeer() {
        releaseStalledPeer.countDown();
        server.stop(0);
        serverThreads.shutdownNow();
    }

    /**
     * Regression: the peer sends headers, then part of the body, then stalls. Before the fix the
     * request timeout only covered the headers (Java 17), so replicate() hung indefinitely.
     */
    @Test
    void peerThatStallsAfterHeadersFailsWithinTheDeadline() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        HttpPeerTransport transport = new HttpPeerTransport(Duration.ofMillis(500));
        assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
            assertThrows(IOException.class, () -> transport.replicate(url, TUPLE)));
    }

    @Test
    void productionDeadlineIsFiveSeconds() {
        assertEquals(Duration.ofSeconds(5), HttpPeerTransport.EXCHANGE_TIMEOUT);
    }
}
