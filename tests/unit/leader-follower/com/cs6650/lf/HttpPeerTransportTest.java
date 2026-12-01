package com.cs6650.lf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;

class HttpPeerTransportTest {

    @Test
    void replicatesAndReadsLocalWithBoundedHttpTransport() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        AtomicReference<String> replicateBody = new AtomicReference<>();
        server.createContext("/internal/replicate", exchange -> {
            replicateBody.set(new String(exchange.getRequestBody().readAllBytes()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/local_read", exchange -> {
            if (exchange.getRequestURI().getQuery().contains("missing")) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                byte[] body = ProtocolJson.mapper().writeValueAsBytes(
                    new VersionedValue("k","v",4,"n1","op4"));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        try {
            HttpPeerTransport transport = new HttpPeerTransport();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            VersionedValue value = new VersionedValue("k","v",4,"n1","op4");
            transport.replicate(origin, value);
            assertTrue(replicateBody.get().contains("operation_id"));

            Optional<VersionedValue> present = transport.localRead(origin, "k");
            assertEquals("v", present.orElseThrow().value());

            Optional<VersionedValue> missing = transport.localRead(origin, "missing");
            assertTrue(missing.isEmpty());
        } finally {
            server.stop(0);
        }
    }
}
