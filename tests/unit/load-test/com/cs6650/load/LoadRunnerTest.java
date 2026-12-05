package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LoadRunnerTest {

    private static final String LF_NODES =
            "http://localhost:8081,http://localhost:8082,http://localhost:8083,http://localhost:8084,http://localhost:8085";
    private static final String LL_NODES =
            "http://localhost:8091,http://localhost:8092,http://localhost:8093,http://localhost:8094,http://localhost:8095";
    private static final URI LEADER = URI.create("http://localhost:8081");

    private static LoadConfig lf(int requests, int writePercent, int threads, boolean warmup) {
        return LoadConfig.parse("--run-id", "test-run", "--database", "leader-follower", "--nodes", LF_NODES,
                "--leader", LEADER.toString(), "--r", "1", "--w", "5",
                "--write-percent", String.valueOf(writePercent), "--requests", String.valueOf(requests),
                "--threads", String.valueOf(threads), "--hot-keys", "5", "--seed", "7",
                "--warmup", String.valueOf(warmup));
    }

    private static LoadRunner.Result run(LoadConfig config, FakeKvTransport transport, Clock clock) throws Exception {
        return new LoadRunner(config, transport, Router.forConfig(config), clock).run();
    }

    private static LoadRunner.Result run(LoadConfig config, FakeKvTransport transport) throws Exception {
        return run(config, transport, FakeClock.ticking());
    }

    @Test
    void everyRequestIsRecordedOnceInRequestOrder() throws Exception {
        FakeKvTransport transport = new FakeKvTransport();
        LoadRunner.Result result = run(lf(2000, 10, 16, true), transport);
        List<AttemptRecord> attempts = result.attempts();
        assertEquals(2000, attempts.size());
        for (int i = 0; i < attempts.size(); i++) {
            assertEquals(i, attempts.get(i).requestId());
            assertEquals("test-run", attempts.get(i).runId());
        }
        assertEquals(200, attempts.stream().filter(a -> a.operation() == OpType.WRITE).count());
        assertEquals(2000 + 5, transport.calls.size(), "timed requests plus one warmup write per key, no retries");
        assertEquals(new LoadRunner.Warmup(true, 5, 5), result.warmup());
    }

    @Test
    void timesComeFromTheInjectedClockRelativeToTheRunStart() throws Exception {
        FakeClock clock = FakeClock.ticking();
        clock.setMillis(1_234_567L);
        LoadRunner.Result result = run(lf(300, 50, 4, true), new FakeKvTransport(), clock);
        long latestEnd = 0;
        for (AttemptRecord a : result.attempts()) {
            assertTrue(a.startOffsetNs() > 0, "warmup happens before the run starts");
            assertTrue(a.latencyNs() > 0);
            assertEquals(a.endOffsetNs() - a.startOffsetNs(), a.latencyNs());
            assertEquals(1_234_567L, a.startEpochMs());
            latestEnd = Math.max(latestEnd, a.endOffsetNs());
        }
        assertEquals(1_234_567L, result.startedAtEpochMs());
        assertTrue(result.wallNanos() > latestEnd, "wall time ends after the last request");
    }

    @Test
    void eachKeysFirstTimedOperationHasBlankGapFieldsEvenAfterWarmup() throws Exception {
        LoadRunner.Result result = run(lf(500, 10, 8, true), new FakeKvTransport());
        List<AttemptRecord> firsts = result.attempts().stream().filter(a -> a.gapNs() == null).toList();
        assertEquals(5, firsts.size(), "one blank gap per hot key");
        assertEquals(5, firsts.stream().map(AttemptRecord::key).distinct().count());
        for (AttemptRecord a : result.attempts()) {
            assertEquals(a.gapNs() == null, a.previousOpSameKey() == null);
            if (a.gapNs() != null) {
                assertTrue(a.gapNs() >= 0);
            }
        }
    }

    @Test
    void warmupGivesEveryKeyAReference() throws Exception {
        LoadRunner.Result warm = run(lf(400, 10, 4, true), new FakeKvTransport());
        for (AttemptRecord a : warm.attempts()) {
            assertNotNull(a.referenceAtStart(), "request " + a.requestId());
            if (a.operation() == OpType.READ) {
                assertEquals(Staleness.FRESH, a.stale(), "a consistent store is never stale");
            }
        }

        LoadRunner.Result cold = run(lf(400, 10, 1, false), new FakeKvTransport());
        assertEquals(new LoadRunner.Warmup(false, 0, 0), cold.warmup());
        assertTrue(cold.attempts().stream().anyMatch(a -> a.stale() == Staleness.NO_REFERENCE),
                "without warmup, reads before a key's first write have no verdict");
        assertTrue(cold.attempts().stream().noneMatch(a -> a.stale() == Staleness.STALE));
    }

    @Test
    void failuresArePreservedAndClassifiedWithoutRetries() throws Exception {
        FakeKvTransport transport = new FakeKvTransport();
        transport.override(call -> switch (call.index() % 10) {
            case 3 -> HttpOutcome.response(503, "{\"error\":\"DEPENDENCY_FAILURE\",\"message\":\"n3 down\"}");
            case 5 -> HttpOutcome.timeout("TimeoutException");
            case 7 -> HttpOutcome.transport("ConnectException: Connection refused");
            case 9 -> HttpOutcome.response(call.method().equals("PUT") ? 201 : 200, "{\"unexpected\":true}");
            default -> null;
        });
        // One thread and no warmup: call index == request id
        LoadRunner.Result result = run(lf(1000, 50, 1, false), transport);
        assertEquals(1000, result.attempts().size());
        assertEquals(1000, transport.calls.size());
        for (AttemptRecord a : result.attempts()) {
            Outcome expected = switch ((int) (a.requestId() % 10)) {
                case 3 -> Outcome.UNAVAILABLE;
                case 5 -> Outcome.TIMEOUT;
                case 7 -> Outcome.TRANSPORT;
                case 9 -> Outcome.PROTOCOL;
                default -> a.outcome() == Outcome.NOT_FOUND ? Outcome.NOT_FOUND : Outcome.OK;
            };
            assertEquals(expected, a.outcome(), "request " + a.requestId());
            if (expected != Outcome.OK && expected != Outcome.NOT_FOUND) {
                assertNull(a.coordinatorNode());
                assertNull(a.returned());
                assertFalse(a.error().isEmpty());
                if (a.operation() == OpType.READ) {
                    assertEquals(Staleness.NOT_JUDGED, a.stale());
                }
            }
        }
        AttemptRecord timeout = result.attempts().get(5);
        assertEquals(0, timeout.httpStatus());
        assertEquals("timeout: TimeoutException", timeout.error());
        assertEquals("http_503:DEPENDENCY_FAILURE", result.attempts().get(3).error());
    }

    @Test
    void failedWritesDoNotBecomeReferences() throws Exception {
        FakeKvTransport transport = new FakeKvTransport();
        transport.override(call -> call.method().equals("PUT") && call.index() >= 5
                ? HttpOutcome.response(503, "{\"error\":\"DEPENDENCY_FAILURE\",\"message\":\"down\"}")
                : null);
        LoadRunner.Result result = run(lf(500, 50, 1, true), transport);
        for (AttemptRecord a : result.attempts()) {
            assertEquals(1, a.referenceAtStart().version(), "only the warmup writes were acknowledged");
            assertFalse(a.inflightWriteAtStart(), "failed writes still end their in-flight count");
        }
    }

    @Test
    void olderTuplesAndNotFoundAfterAReferenceAreStale() throws Exception {
        FakeKvTransport transport = new FakeKvTransport();
        VersionedValue firstHot1 = new VersionedValue("hot-1", "warmup", 1, "n1", "op-0");
        transport.override(call -> {
            if (!call.method().equals("GET")) {
                return null;
            }
            if (call.key().equals("hot-1")) {
                return HttpOutcome.response(200, FakeKvTransport.valueReply(firstHot1, "n2")); // never advances
            }
            if (call.key().equals("hot-2")) {
                return HttpOutcome.response(404, "{\"error\":\"NOT_FOUND\",\"message\":\"Key not found\"}");
            }
            return null;
        });
        LoadRunner.Result result = run(lf(1000, 50, 1, true), transport);
        int checked = 0;
        for (AttemptRecord a : result.attempts()) {
            if (a.operation() != OpType.READ) {
                continue;
            }
            if (a.key().equals("hot-1")) {
                Staleness expected = a.referenceAtStart().version() > 1 ? Staleness.STALE : Staleness.FRESH;
                assertEquals(expected, a.stale(), "request " + a.requestId());
                checked++;
            } else if (a.key().equals("hot-2")) {
                assertEquals(Outcome.NOT_FOUND, a.outcome());
                assertEquals(Staleness.STALE, a.stale(), "404 after warmup is stale");
                checked++;
            } else {
                assertEquals(Staleness.FRESH, a.stale());
            }
        }
        assertTrue(checked > 100);
        assertTrue(result.attempts().stream().anyMatch(a -> a.key().equals("hot-1") && a.stale() == Staleness.STALE));
    }

    @Test
    void leaderFollowerSendsWritesToTheLeaderAndSpreadsReadsEvenly() throws Exception {
        LoadRunner.Result result = run(lf(1000, 50, 8, true), new FakeKvTransport());
        Map<String, Integer> readTargets = new HashMap<>();
        for (AttemptRecord a : result.attempts()) {
            if (a.operation() == OpType.WRITE) {
                assertEquals(LEADER.toString(), a.targetNode());
                assertEquals("n1", a.coordinatorNode());
            } else {
                readTargets.merge(a.targetNode(), 1, Integer::sum);
                assertEquals(FakeKvTransport.nodeId(URI.create(a.targetNode())), a.coordinatorNode());
            }
        }
        assertEquals(5, readTargets.size());
        readTargets.forEach((node, n) -> assertEquals(100, n, node));
    }

    @Test
    void leaderlessSpreadsEverythingOverTheNodes() throws Exception {
        LoadConfig config = LoadConfig.parse("--run-id", "ll", "--database", "leaderless", "--nodes", LL_NODES,
                "--r", "1", "--w", "5", "--write-percent", "50", "--requests", "1000", "--threads", "4",
                "--hot-keys", "5", "--warmup", "false");
        LoadRunner.Result result = run(config, new FakeKvTransport());
        Map<String, Integer> coordinators = new HashMap<>();
        for (AttemptRecord a : result.attempts()) {
            coordinators.merge(a.coordinatorNode() == null ? "none" : a.coordinatorNode(), 1, Integer::sum);
        }
        // 1000 requests over 5 nodes; a 404 reply has no node_id, so count the targets for the exact split
        Map<String, Integer> targets = new HashMap<>();
        result.attempts().forEach(a -> targets.merge(a.targetNode(), 1, Integer::sum));
        assertEquals(5, targets.size());
        targets.forEach((node, n) -> assertEquals(200, n, node));
        assertTrue(coordinators.keySet().containsAll(List.of("n1", "n2", "n3", "n4", "n5")));
    }

    /**
     * Makes the in-flight window deterministic: the first timed write blocks until a read on the
     * same key has been sent, so that read must see the write as in flight.
     */
    @Test
    void readDuringAnUnansweredWriteIsFlaggedInflight() throws Exception {
        FakeKvTransport transport = new FakeKvTransport();
        CountDownLatch readSent = new CountDownLatch(1);
        AtomicReference<String> blockedKey = new AtomicReference<>();
        transport.override(call -> {
            if (call.method().equals("PUT") && blockedKey.compareAndSet(null, call.key())) {
                try {
                    assertTrue(readSent.await(10, TimeUnit.SECONDS), "no read on " + call.key() + " arrived");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            } else if (call.method().equals("GET") && call.key().equals(blockedKey.get())) {
                readSent.countDown();
            }
            return null;
        });
        LoadRunner.Result result = run(lf(400, 50, 2, false), transport);
        assertEquals(0, readSent.getCount());
        assertTrue(result.attempts().stream().anyMatch(a -> a.operation() == OpType.READ
                && a.key().equals(blockedKey.get()) && a.inflightWriteAtStart()));
    }

    @Test
    void aWorkerThatThrowsAbortsTheRun() {
        KvTransport broken = new KvTransport() {
            @Override
            public HttpOutcome put(URI origin, String key, String value) {
                return HttpOutcome.response(201,
                        "{\"key\":\"" + key + "\",\"version\":1,\"writer_id\":\"n1\",\"operation_id\":\"op\",\"node_id\":\"n1\"}");
            }

            @Override
            public HttpOutcome get(URI origin, String key) {
                throw new IllegalStateException("bug in the client");
            }
        };
        LoadConfig config = lf(100, 50, 4, true);
        LoadRunner runner = new LoadRunner(config, broken, Router.forConfig(config), FakeClock.ticking());
        IllegalStateException e = assertThrows(IllegalStateException.class, runner::run);
        assertEquals("bug in the client", e.getCause().getMessage());
    }

    @Test
    void sameSeedSendsTheSameOperationsInTheSameOrder() throws Exception {
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        for (List<String> sink : List.of(first, second)) {
            FakeKvTransport transport = new FakeKvTransport();
            run(lf(300, 10, 1, true), transport);
            transport.calls.forEach(c -> sink.add(c.method() + " " + c.key() + " " + c.origin()));
        }
        assertEquals(first, second);
    }
}
