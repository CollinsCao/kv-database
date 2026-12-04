package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RunSummaryTest {

    private static final LoadConfig CONFIG = LoadConfig.parse("--run-id", "lf-r1-w5-w10",
            "--database", "leader-follower",
            "--nodes", "http://n1:8080,http://n2:8080,http://n3:8080,http://n4:8080,http://n5:8080",
            "--leader", "http://n1:8080", "--r", "1", "--w", "5", "--write-percent", "10", "--requests", "100",
            "--threads", "8", "--hot-keys", "3", "--seed", "9", "--commit", "abc", "--image", "img");

    private static final VersionedValue V1 = new VersionedValue("hot-1", "a", 1, "n1", "op1");
    private static final VersionedValue V2 = new VersionedValue("hot-1", "b", 2, "n1", "op2");

    private static long nextId;

    private static AttemptRecord read(Outcome outcome, Staleness stale, boolean inflight, String node, long latencyMs) {
        int status = switch (outcome) {
            case OK -> 200;
            case NOT_FOUND -> 404;
            case UNAVAILABLE -> 503;
            default -> 0;
        };
        return new AttemptRecord("lf-r1-w5-w10", nextId++, "hot-1", OpType.READ, "http://" + node + ":8080",
                outcome == Outcome.OK ? node : null, 0, 0, latencyMs * 1_000_000, status,
                outcome == Outcome.OK ? V1 : null, stale == Staleness.NO_REFERENCE ? null : V2, stale,
                null, null, inflight, outcome, outcome == Outcome.OK ? "" : "x");
    }

    private static AttemptRecord write(Outcome outcome, long latencyMs) {
        return new AttemptRecord("lf-r1-w5-w10", nextId++, "hot-1", OpType.WRITE, "http://n1:8080",
                outcome == Outcome.OK ? "n1" : null, 0, 0, latencyMs * 1_000_000, outcome == Outcome.OK ? 201 : 0,
                outcome == Outcome.OK ? V2 : null, V1, null, null, null, false, outcome,
                outcome == Outcome.OK ? "" : "x");
    }

    /** 8 reads and 2 writes with a known breakdown. */
    private static List<AttemptRecord> sample() {
        List<AttemptRecord> a = new ArrayList<>();
        a.add(read(Outcome.OK, Staleness.STALE, true, "n2", 50));
        a.add(read(Outcome.NOT_FOUND, Staleness.STALE, false, "n3", 50));
        a.add(read(Outcome.OK, Staleness.FRESH, false, "n2", 60));
        a.add(read(Outcome.OK, Staleness.FRESH, true, "n4", 70));
        a.add(read(Outcome.OK, Staleness.FRESH, false, "n5", 80));
        a.add(read(Outcome.OK, Staleness.NO_REFERENCE, false, "n1", 90));
        a.add(read(Outcome.UNAVAILABLE, Staleness.NOT_JUDGED, false, "n3", 100));
        a.add(read(Outcome.TIMEOUT, Staleness.NOT_JUDGED, true, "n4", 30_000));
        a.add(write(Outcome.OK, 1_000));
        a.add(write(Outcome.TRANSPORT, 5));
        return a;
    }

    private static RunSummary summarize(List<AttemptRecord> attempts) {
        return RunSummary.from(CONFIG, new LoadRunner.Result(attempts, new LoadRunner.Warmup(true, 3, 3),
                1_700_000_000_000L, 2_000_000_000L), "17.0.20");
    }

    @Test
    void stalenessDenominatorIsOnlyJudgedReads() {
        RunSummary.Stale s = summarize(sample()).staleness();
        assertEquals(8, s.reads());
        assertEquals(2, s.stale());
        assertEquals(3, s.fresh());
        assertEquals(5, s.judged());
        assertEquals(1, s.noReference());
        assertEquals(2, s.notJudged());
        assertEquals(1, s.staleNotFound());
        assertEquals(0.4, s.staleRate(), 1e-12);
        assertEquals(3, s.readsWithInflightWriteAtStart());
        assertEquals(1, s.staleWithInflightWriteAtStart());
    }

    @Test
    void staleReadsAreAttributedToTheReplyingNode() {
        Map<String, RunSummary.NodeStale> byNode = summarize(sample()).staleness().byNode();
        // Judged reads only: n2 had a stale and a fresh read, the stale 404 has no node_id,
        // and the no-reference read on n1 and the failed reads on n3/n4 are outside the denominator
        assertEquals(Map.of(
                "n2", new RunSummary.NodeStale(2, 1),
                "n4", new RunSummary.NodeStale(1, 0),
                "n5", new RunSummary.NodeStale(1, 0),
                RunSummary.UNATTRIBUTED, new RunSummary.NodeStale(1, 1)), byNode);
        long judged = byNode.values().stream().mapToLong(RunSummary.NodeStale::judged).sum();
        long stale = byNode.values().stream().mapToLong(RunSummary.NodeStale::stale).sum();
        assertEquals(summarize(sample()).staleness().judged(), judged);
        assertEquals(summarize(sample()).staleness().stale(), stale);
    }

    @Test
    void staleRateIsNullWhenNothingWasJudged() {
        RunSummary summary = summarize(List.of(read(Outcome.TIMEOUT, Staleness.NOT_JUDGED, false, "n1", 5)));
        assertNull(summary.staleness().staleRate());
    }

    @Test
    void everyOutcomeIsCountedSeparatelyIncludingZeros() {
        RunSummary summary = summarize(sample());
        Map<String, Long> reads = summary.outcomes().get("read");
        assertEquals(List.of("ok", "not_found", "unavailable", "other_http", "timeout", "transport", "protocol"),
                List.copyOf(reads.keySet()));
        assertEquals(5L, reads.get("ok"));
        assertEquals(1L, reads.get("not_found"));
        assertEquals(1L, reads.get("unavailable"));
        assertEquals(1L, reads.get("timeout"));
        assertEquals(0L, reads.get("protocol"));
        assertEquals(1L, summary.outcomes().get("write").get("transport"));
        assertEquals(6L, summary.outcomes().get("all").get("ok"));
        assertEquals(6, summary.successful());
        assertEquals(4, summary.unsuccessful());
    }

    @Test
    void requestedAndObservedRatiosAreBothReported() {
        RunSummary summary = summarize(sample());
        assertEquals(new RunSummary.Counts(100, 10, 90), summary.requested());
        assertEquals(new RunSummary.Observed(10, 2, 8, 20.0), summary.observed());
        assertEquals(10, summary.writePercentRequested());
        assertEquals(90, summary.readPercentRequested());
    }

    @Test
    void throughputUsesTheWallTime() {
        RunSummary summary = summarize(sample());
        assertEquals(2_000.0, summary.wallTimeMs(), 1e-9);
        assertEquals(5.0, summary.attemptsPerSecond(), 1e-9);
        assertEquals(3.0, summary.successfulPerSecond(), 1e-9);
    }

    @Test
    void latencyIsSplitByOperationAndOutcome() {
        RunSummary summary = summarize(sample());
        RunSummary.OpLatency reads = summary.latencyMs().get("read");
        assertEquals(8, reads.all().count());
        assertEquals(30_000.0, reads.all().maxMs(), 1e-9, "the timeout stays in the all-attempts tail");
        assertEquals(5, reads.ok().count());
        assertEquals(90.0, reads.ok().maxMs(), 1e-9);
        assertEquals(1, summary.latencyMs().get("write").ok().count());

        RunSummary readOnly = summarize(List.of(read(Outcome.OK, Staleness.FRESH, false, "n1", 50)));
        assertNull(readOnly.latencyMs().get("write").all(), "no writes means no write statistics, not zeros");
    }

    @Test
    void nodeDistributionCountsTargetsAndReplyingNodes() {
        RunSummary.NodeDistribution d = summarize(sample()).nodeDistribution();
        assertEquals(Map.of("http://n1:8080", 2L), d.target().get("write"));
        assertEquals(2L, d.target().get("read").get("http://n2:8080"));
        assertEquals(2L, d.target().get("read").get("http://n3:8080"));
        assertEquals(Map.of("n1", 1L, "n2", 2L, "n4", 1L, "n5", 1L), d.coordinator().get("read"),
                "only parsed replies carry a node_id");
    }

    @Test
    void runSettingsAreRecorded() {
        RunSummary s = summarize(sample());
        assertEquals("lf-r1-w5-w10", s.runId());
        assertEquals("leader-follower", s.database());
        assertEquals(List.of(5, 1, 5), List.of(s.n(), s.r(), s.w()));
        assertEquals(9L, s.seed());
        assertEquals(3, s.hotKeys());
        assertEquals(8, s.threads());
        assertEquals(200, s.writeDelayMs());
        assertEquals(50, s.readDelayMs());
        assertEquals("abc", s.commit());
        assertEquals("img", s.image());
        assertEquals("17.0.20", s.javaVersion());
        assertEquals("http://n1:8080", s.leader());
        assertEquals(5, s.nodes().size());
        assertEquals(new LoadRunner.Warmup(true, 3, 3), s.warmup());
    }

    @Test
    void jsonUsesSnakeCaseAndKeepsNulls() throws Exception {
        RunSummary summary = summarize(List.of(read(Outcome.OK, Staleness.FRESH, false, "n1", 50)));
        JsonNode json = new ObjectMapper().readTree(summary.toJson());
        assertEquals("lf-r1-w5-w10", json.get("run_id").asText());
        assertEquals(2_000.0, json.get("wall_time_ms").asDouble(), 1e-9);
        assertEquals(0.0, json.get("staleness").get("stale_rate").asDouble(), 1e-12);
        assertTrue(json.get("latency_ms").get("write").get("all").isNull());
        assertEquals(1, json.get("latency_ms").get("read").get("ok").get("count").asInt());
        assertTrue(json.get("latency_ms").get("read").get("ok").has("p999_ms"));
        assertEquals(1, json.get("node_distribution").get("coordinator").get("read").get("n1").asInt());
        assertEquals(3, json.get("warmup").get("ok").asInt());
        assertEquals(0, json.get("warmup").get("failed").asInt());
        assertEquals(1, json.get("outcomes").get("read").get("ok").asInt());
        assertEquals(1, json.get("staleness").get("by_node").get("n1").get("judged").asInt());
    }
}
