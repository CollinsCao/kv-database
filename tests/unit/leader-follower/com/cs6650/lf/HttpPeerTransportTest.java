package com.cs6650.lf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
                byte[] body = ProtocolJson.mapper().writeValueAsBytes(java.util.Map.of(
                    "key","k","value","v","version",4L,
                    "writer_id","n1","operation_id","op4","node_id","n2"));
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

    @Test
    void testMissingNodeId() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/local_read", exchange -> {
            byte[] body = ProtocolJson.mapper().writeValueAsBytes(java.util.Map.of(
                "key","k","value","v","version",4L,
                "writer_id","n1","operation_id","op4")); // missing node_id
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            HttpPeerTransport transport = new HttpPeerTransport();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();

            Exception exception = assertThrows(Exception.class, () -> {
                transport.localRead(origin, "k");
            });
            assertTrue(exception.getMessage().contains("node_id"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testStalledHttpResponse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        CountDownLatch latch = new CountDownLatch(1);
        server.createContext("/stalled_response", exchange -> {
            // Intentionally stall the response
            try {
                latch.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        try {
            HttpPeerTransport transport = new HttpPeerTransport();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();

            // Start the localRead in a new thread
            Thread readThread = new Thread(() -> {
                try {
                    transport.localRead(origin, "k");
                } catch (Exception e) {
                    // Handle exception
                }
            });
            readThread.start();

            // Wait a moment to ensure the request is sent
            Thread.sleep(100);

            // Now complete the response
            latch.countDown();

            // Wait for the readThread to finish
            readThread.join();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testIncompleteHttpResponse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        CountDownLatch keepOpen = new CountDownLatch(1);
        server.createContext("/local_read", exchange -> {
            byte[] body = ProtocolJson.mapper().writeValueAsBytes(java.util.Map.of(
                "key","k","value","v","version",4L,
                "writer_id","n1","operation_id","op4","node_id","n2"));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length + 100);
            exchange.getResponseBody().write(body, 0, body.length / 2);
            try {
                keepOpen.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        try {
            HttpPeerTransport transport = new HttpPeerTransport(
                java.net.http.HttpClient.newBuilder().build(), ProtocolJson.mapper(), Duration.ofMillis(250));
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            Exception exception = assertThrows(Exception.class,
                () -> transport.localRead(origin, "k"));
            assertTrue(exception.getMessage().contains("did not complete within"));
        } finally {
            keepOpen.countDown();
            server.stop(0);
        }
    }

    @Test
    void incompleteReplicationBodyIsCancelledAtExchangeDeadline() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        CountDownLatch keepOpen = new CountDownLatch(1);
        server.createContext("/internal/replicate", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write(new byte[]{1, 2, 3});
            try {
                keepOpen.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            HttpPeerTransport transport = new HttpPeerTransport(java.net.http.HttpClient.newBuilder().build(),
                ProtocolJson.mapper(), Duration.ofMillis(250));
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            long started = System.nanoTime();
            Exception error = assertThrows(Exception.class,
                () -> transport.replicate(origin, new VersionedValue("k", "v", 1, "n1", "op1")));
            long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(error.getMessage().contains("did not complete within"));
            assertTrue(elapsedMs < 1500, "elapsed=" + elapsedMs);
        } finally {
            keepOpen.countDown();
            server.stop(0);
        }
    }

    @Test
    void stalledReadBodyTimesOutAndSubsequentRequestCanProgress() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        CountDownLatch keepOpen = new CountDownLatch(1);
        server.createContext("/local_read", exchange -> {
            if (exchange.getRequestURI().getQuery().contains("stalled")) {
                byte[] partial = "{\"key\":\"stalled\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, partial.length + 100);
                exchange.getResponseBody().write(partial);
                try {
                    keepOpen.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    exchange.close();
                }
            } else {
                byte[] body = ProtocolJson.mapper().writeValueAsBytes(java.util.Map.of(
                    "key","ok","value","v","version",1L,
                    "writer_id","n1","operation_id","op1","node_id","n2"));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            }
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        try {
            HttpPeerTransport transport = new HttpPeerTransport(
                java.net.http.HttpClient.newBuilder().build(), ProtocolJson.mapper(), Duration.ofMillis(250));
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThrows(Exception.class, () -> transport.localRead(origin, "stalled"));
            Optional<VersionedValue> ok = transport.localRead(origin, "ok");
            assertEquals("v", ok.orElseThrow().value());
        } finally {
            keepOpen.countDown();
            server.stop(0);
        }
    }
}
