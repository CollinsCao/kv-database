package com.cs6650.load;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.WriteRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class LoadClientTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return LoadClient.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private static String[] args(String nodes, String leader, Path output, String... extra) {
        List<String> args = new ArrayList<>(List.of("--run-id", "e2e", "--database", "leader-follower",
                "--nodes", nodes, "--leader", leader, "--r", "1", "--w", "5", "--write-percent", "10",
                "--requests", "300", "--threads", "4", "--hot-keys", "5", "--timeout-ms", "5000",
                "--output", output.toString()));
        args.addAll(List.of(extra));
        return args.toArray(String[]::new);
    }

    @Test
    void helpExitsZero() {
        assertEquals(0, run("--help"));
        assertTrue(out.toString(StandardCharsets.UTF_8).startsWith("Usage:"));
    }

    @Test
    void invalidArgumentsExitTwoWithTheReason() {
        assertEquals(2, run("--run-id", "x"));
        assertTrue(err.toString(StandardCharsets.UTF_8).startsWith("error: --database is required"));
    }

    @Test
    void existingResultsAreNeverOverwritten(@TempDir Path dir) throws Exception {
        Path earlier = dir.resolve("summary.json");
        Files.writeString(earlier, "earlier run");
        String nodes = "http://a:1,http://b:1,http://c:1,http://d:1,http://e:1";
        assertEquals(2, run(args(nodes, "http://a:1", dir)));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("already exists"));
        assertEquals("earlier run", Files.readString(earlier));
        assertFalse(Files.exists(dir.resolve("attempts.csv")));
    }

    /**
     * End to end over real HTTP on the loopback interface: five in-process servers share one
     * consistent store, standing in for a five-node cluster.
     */
    @Test
    void runWritesBothFilesAgainstAFiveNodeHttpCluster(@TempDir Path dir) throws Exception {
        Map<String, long[]> versions = new HashMap<>();
        List<HttpServer> servers = new ArrayList<>();
        ExecutorService threads = Executors.newCachedThreadPool();
        try {
            List<String> origins = new ArrayList<>();
            for (int i = 1; i <= 5; i++) {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                String nodeId = "n" + i;
                server.createContext("/kv", exchange -> handle(exchange, nodeId, versions));
                server.setExecutor(threads);
                server.start();
                servers.add(server);
                origins.add("http://127.0.0.1:" + server.getAddress().getPort());
            }
            Path output = dir.resolve("e2e");

            assertEquals(0, run(args(String.join(",", origins), origins.get(0), output)),
                    () -> err.toString(StandardCharsets.UTF_8));

            List<String> lines = Files.readAllLines(output.resolve("attempts.csv"), StandardCharsets.UTF_8);
            assertEquals(301, lines.size());
            assertEquals(String.join(",", AttemptsCsv.HEADER), lines.get(0));

            JsonNode summary = new ObjectMapper().readTree(output.resolve("summary.json").toFile());
            assertEquals(300, summary.get("successful").asInt(), "a consistent cluster after warmup: all ok");
            assertEquals(0, summary.get("staleness").get("stale").asInt());
            assertEquals(270, summary.get("staleness").get("judged").asInt());
            assertEquals(30, summary.get("observed").get("writes").asInt());
            assertEquals(30, summary.get("node_distribution").get("coordinator").get("write").get("n1").asInt());
            for (int i = 1; i <= 5; i++) {
                assertEquals(54, summary.get("node_distribution").get("coordinator").get("read").get("n" + i).asInt());
            }
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("run e2e done"));
        } finally {
            servers.forEach(s -> s.stop(0));
            threads.shutdownNow();
        }
    }

    // A minimal consistent KV node: PUT assigns the next version, GET returns the latest
    private static void handle(HttpExchange exchange, String nodeId, Map<String, long[]> versions) throws IOException {
        ObjectMapper json = ProtocolJson.mapper();
        Map<String, Object> reply = new LinkedHashMap<>();
        int status;
        if ("PUT".equals(exchange.getRequestMethod())) {
            WriteRequest request = json.readValue(exchange.getRequestBody(), WriteRequest.class);
            long version;
            synchronized (versions) {
                version = ++versions.computeIfAbsent(request.key(), k -> new long[1])[0];
            }
            reply.put("key", request.key());
            reply.put("version", version);
            reply.put("writer_id", "n1");
            reply.put("operation_id", "op-" + request.key() + "-" + version);
            reply.put("node_id", nodeId);
            status = 201;
        } else {
            String key = URLDecoder.decode(exchange.getRequestURI().getRawQuery().substring("key=".length()),
                    StandardCharsets.UTF_8);
            long version;
            synchronized (versions) {
                long[] v = versions.get(key);
                version = v == null ? 0 : v[0];
            }
            if (version == 0) {
                reply.put("error", "NOT_FOUND");
                reply.put("message", "Key not found");
                status = 404;
            } else {
                reply.put("key", key);
                reply.put("value", "v");
                reply.put("version", version);
                reply.put("writer_id", "n1");
                reply.put("operation_id", "op-" + key + "-" + version);
                reply.put("node_id", nodeId);
                status = 200;
            }
        }
        byte[] body = json.writeValueAsBytes(reply);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
