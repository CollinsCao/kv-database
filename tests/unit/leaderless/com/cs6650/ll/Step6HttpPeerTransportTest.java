package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.sun.net.httpserver.HttpServer;

/**
 * Step 6: the real HTTP transport against a tiny in-process server (JDK built-in HttpServer on
 * a random localhost port). This plays the role of a peer so we can control what it answers.
 */
class Step6HttpPeerTransportTest {
    private static final VersionedValue TUPLE = new VersionedValue("k", "v", 3, "n1", "op-1");

    private HttpServer server;
    private final AtomicReference<Integer> statusToReturn = new AtomicReference<>(204);
    private final AtomicReference<String> receivedMethod = new AtomicReference<>();
    private final AtomicReference<String> receivedBody = new AtomicReference<>();

    @BeforeEach
    void startFakePeer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/replicate", exchange -> {
            receivedMethod.set(exchange.getRequestMethod());
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes()));
            exchange.sendResponseHeaders(statusToReturn.get(), -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopFakePeer() {
        server.stop(0);
    }

    private String peerUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void sendsTheExactTupleWithPut() throws Exception {
        new HttpPeerTransport().replicate(peerUrl(), TUPLE);

        assertEquals("PUT", receivedMethod.get());
        VersionedValue sent = ProtocolJson.mapper().readValue(receivedBody.get(), VersionedValue.class);
        assertEquals(TUPLE, sent);
    }

    @Test
    void non204ResponseIsAFailure() {
        statusToReturn.set(500);
        assertThrows(IOException.class,
                () -> new HttpPeerTransport().replicate(peerUrl(), TUPLE));
    }

    @Test
    void unreachablePeerIsAFailure() {
        String deadUrl = peerUrl();
        server.stop(0);   // nothing listens on that port any more
        assertThrows(IOException.class, () -> new HttpPeerTransport().replicate(deadUrl, TUPLE));
    }
}
