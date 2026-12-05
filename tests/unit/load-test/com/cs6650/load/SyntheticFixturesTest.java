package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Generates the SYNTHETIC example outputs in experiments/fixtures/ that the plotting pipeline is
 * developed against, and fails if the committed copies no longer match what the client writes.
 * The numbers are simulated, not measured: never use them in the report.
 *
 * Regenerate after an intentional format change:
 *   mvn -pl clients/load-test -am test -Dtest=SyntheticFixturesTest -Dfixtures.update=true -Dsurefire.failIfNoSpecifiedTests=false
 */
class SyntheticFixturesTest {

    static final String RUN_ID = "synthetic-lf-r1-w1-w10";

    /** Simulated time: only the transport moves it, by each simulated request's latency. */
    private static final class SimulatedClock implements Clock {
        private static final long EPOCH_MS = 1_767_225_600_000L; // 2026-01-01T00:00:00Z
        private long nanos = 1_000_000;

        void advanceMs(double ms) {
            nanos += Math.round(ms * 1_000_000);
        }

        @Override
        public long nanoTime() {
            return nanos;
        }

        @Override
        public long epochMillis() {
            return EPOCH_MS + nanos / 1_000_000;
        }
    }

    /**
     * A simulated LF cluster at W=1/R=1: the leader (n1) always has the latest value; a follower
     * lags with a probability that grows with its position in the replication order (n2..n5).
     * Writes cost 200 ms plus a heavy tail; reads 50 ms plus jitter. A few requests fail on purpose.
     */
    private static final class SimulatedCluster implements KvTransport {
        private final SimulatedClock clock;
        private final Random random = new Random(2026);
        private final Map<String, VersionedValue> latest = new HashMap<>();
        private final Map<String, VersionedValue> previous = new HashMap<>();
        private int puts;
        private int gets;
        private int versionsIssued;

        SimulatedCluster(SimulatedClock clock) {
            this.clock = clock;
        }

        @Override
        public HttpOutcome put(URI origin, String key, String value) {
            if (++puts == 12) { // the 7th timed write; the first 5 puts are the warmup
                clock.advanceMs(1_200);
                return HttpOutcome.response(503, "{\"error\":\"DEPENDENCY_FAILURE\",\"message\":\"follower n4 unreachable\"}");
            }
            double tail = random.nextDouble() < 0.1 ? 800 + random.nextDouble() * 4_000 : random.nextDouble() * 60;
            clock.advanceMs(200 + tail);
            VersionedValue current = latest.get(key);
            VersionedValue next = new VersionedValue(key, value, current == null ? 1 : current.version() + 1, "n1",
                    "op-" + (++versionsIssued));
            if (current != null) {
                previous.put(key, current);
            }
            latest.put(key, next);
            return HttpOutcome.response(201, String.format(
                    "{\"key\":\"%s\",\"version\":%d,\"writer_id\":\"n1\",\"operation_id\":\"%s\",\"node_id\":\"n1\"}",
                    key, next.version(), next.operation_id()));
        }

        @Override
        public HttpOutcome get(URI origin, String key) {
            gets++;
            String node = "n" + (origin.getPort() % 10);
            if (gets == 40) {
                clock.advanceMs(30_000);
                return HttpOutcome.timeout("TimeoutException");
            }
            if (gets == 90) {
                clock.advanceMs(3);
                return HttpOutcome.transport("ConnectException: Connection refused");
            }
            clock.advanceMs(50 + random.nextDouble() * 15);
            int followerRank = origin.getPort() % 10 - 1; // 0 for the leader, 1..4 for n2..n5
            boolean lagging = followerRank > 0 && random.nextDouble() < 0.08 * followerRank;
            VersionedValue value = lagging ? previous.get(key) : latest.get(key);
            if (value == null || (lagging && random.nextDouble() < 0.1)) {
                return HttpOutcome.response(404, "{\"error\":\"NOT_FOUND\",\"message\":\"Key not found\"}");
            }
            return HttpOutcome.response(200, FakeKvTransport.valueReply(value, node));
        }
    }

    static void generate(Path dir) throws Exception {
        LoadConfig config = LoadConfig.parse("--run-id", RUN_ID, "--database", "leader-follower",
                "--nodes", "http://n1:8081,http://n2:8082,http://n3:8083,http://n4:8084,http://n5:8085",
                "--leader", "http://n1:8081", "--r", "1", "--w", "1", "--write-percent", "10",
                "--requests", "200", "--threads", "1", "--hot-keys", "5", "--seed", "1",
                "--commit", "synthetic", "--image", "synthetic");
        SimulatedClock clock = new SimulatedClock();
        LoadRunner.Result result = new LoadRunner(config, new SimulatedCluster(clock), Router.forConfig(config), clock).run();
        Files.createDirectories(dir);
        AttemptsCsv.write(dir.resolve(LoadClient.ATTEMPTS_FILE), result.attempts());
        RunSummary.from(config, result, "synthetic").write(dir.resolve(LoadClient.SUMMARY_FILE));
    }

    private static Path committed() {
        return Path.of(System.getProperty("assignment.root"), "experiments", "fixtures", RUN_ID);
    }

    @Test
    void committedFixturesMatchWhatTheClientWrites(@TempDir Path tmp) throws Exception {
        if (Boolean.getBoolean("fixtures.update")) {
            generate(committed());
        }
        generate(tmp);
        for (String file : new String[]{LoadClient.ATTEMPTS_FILE, LoadClient.SUMMARY_FILE}) {
            Path expected = committed().resolve(file);
            assertTrue(Files.exists(expected), expected + " is missing; regenerate with -Dfixtures.update=true");
            assertEquals(Files.readString(expected, StandardCharsets.UTF_8),
                    Files.readString(tmp.resolve(file), StandardCharsets.UTF_8),
                    file + " is out of date; regenerate with -Dfixtures.update=true");
        }
    }

    @Test
    void fixturesCoverEveryCaseThePlotsMustHandle(@TempDir Path tmp) throws Exception {
        generate(tmp);
        String csv = Files.readString(tmp.resolve(LoadClient.ATTEMPTS_FILE), StandardCharsets.UTF_8);
        for (String marker : new String[]{",true,", ",false,", "http_404:NOT_FOUND", "http_503:DEPENDENCY_FAILURE",
                "timeout: ", "transport: ", ",read,", ",write,"}) {
            assertTrue(csv.contains(marker), "fixture lacks " + marker);
        }
    }
}
