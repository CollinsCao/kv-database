package com.cs6650.load;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * summary.json: the run's settings and the counts derived from its attempts.
 * Every count is computed from the same AttemptRecords that go into attempts.csv, so the two files
 * cannot disagree. Field names are written in snake_case.
 *
 * @param successful   requests whose outcome is ok
 * @param unsuccessful every other request; see outcomes for the breakdown (not_found included)
 * @param outcomes     "read", "write" and "all", each mapping every Outcome name to its count
 * @param latencyMs    "read" and "write"; "all" covers every attempt, "ok" only successful ones;
 *                     null where there were none
 */
public record RunSummary(
        String runId,
        String database,
        int n,
        int r,
        int w,
        int writePercentRequested,
        int readPercentRequested,
        Counts requested,
        Observed observed,
        long seed,
        int hotKeys,
        int threads,
        long timeoutMs,
        int writeDelayMs,
        int readDelayMs,
        String commit,
        String image,
        String javaVersion,
        List<String> nodes,
        String leader,
        long startedAtEpochMs,
        double wallTimeMs,
        Double attemptsPerSecond,
        Double successfulPerSecond,
        long successful,
        long unsuccessful,
        LoadRunner.Warmup warmup,
        Map<String, Map<String, Long>> outcomes,
        Map<String, OpLatency> latencyMs,
        Stale staleness,
        NodeDistribution nodeDistribution) {

    public record Counts(long total, long writes, long reads) {}

    /** What actually ran; writePercent is computed, not copied from the request. */
    public record Observed(long total, long writes, long reads, double writePercent) {}

    public record OpLatency(LatencyStats all, LatencyStats ok) {}

    /**
     * Read staleness. judged = stale + fresh is the denominator of staleRate.
     * Reads with no reference (noReference) or that failed (notJudged) are outside it.
     *
     * @param staleNotFound                 stale reads that were 404s, part of stale
     * @param staleRate                     stale / judged; null if nothing was judged
     * @param readsWithInflightWriteAtStart reads that started while a write to their key was in flight
     * @param staleWithInflightWriteAtStart of those, the ones judged stale
     * @param byNode                        judged and stale reads per replying node_id, for the PDF's
     *                                      "stale reads from Followers or non-Write Coordinator nodes";
     *                                      a 404 carries no node_id, so those count under "unattributed"
     */
    public record Stale(
            long reads, long judged, long stale, long fresh, long noReference, long notJudged,
            long staleNotFound, Double staleRate,
            long readsWithInflightWriteAtStart, long staleWithInflightWriteAtStart,
            Map<String, NodeStale> byNode) {}

    /** Judged reads answered by one node, and how many of them were stale. */
    public record NodeStale(long judged, long stale) {}

    /** The byNode key for judged reads whose reply had no node_id (404s). */
    public static final String UNATTRIBUTED = "unattributed";

    /**
     * @param target      "read"/"write" to the origin the client sent to, to its count
     * @param coordinator "read"/"write" to the replying node_id, to its count (parsed replies only)
     */
    public record NodeDistribution(Map<String, Map<String, Long>> target, Map<String, Map<String, Long>> coordinator) {}

    private static final ObjectMapper JSON = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    public static RunSummary from(LoadConfig config, LoadRunner.Result result, String javaVersion) {
        List<AttemptRecord> attempts = result.attempts();
        long writes = attempts.stream().filter(a -> a.operation() == OpType.WRITE).count();
        long reads = attempts.size() - writes;
        long successful = attempts.stream().filter(a -> a.outcome() == Outcome.OK).count();
        double wallSeconds = result.wallNanos() / 1e9;

        return new RunSummary(
                config.runId(), config.database().cliName(), config.n(), config.r(), config.w(),
                config.writePercent(), 100 - config.writePercent(),
                new Counts(config.requests(), config.writeCount(), config.readCount()),
                new Observed(attempts.size(), writes, reads,
                        attempts.isEmpty() ? 0 : 100.0 * writes / attempts.size()),
                config.seed(), config.hotKeys(), config.threads(), config.timeout().toMillis(),
                config.writeDelayMs(), config.readDelayMs(), config.commit(), config.image(), javaVersion,
                config.nodes().stream().map(URI::toString).toList(),
                config.leader() == null ? null : config.leader().toString(),
                result.startedAtEpochMs(), result.wallNanos() / 1e6,
                wallSeconds > 0 ? attempts.size() / wallSeconds : null,
                wallSeconds > 0 ? successful / wallSeconds : null,
                successful, attempts.size() - successful,
                result.warmup(),
                outcomes(attempts),
                latencies(attempts),
                staleness(attempts),
                nodeDistribution(attempts));
    }

    public void write(Path file) throws IOException {
        Files.writeString(file, toJson() + "\n", StandardCharsets.UTF_8);
    }

    public String toJson() throws IOException {
        return JSON.writeValueAsString(this);
    }

    private static Map<String, Map<String, Long>> outcomes(List<AttemptRecord> attempts) {
        Map<String, Map<String, Long>> byOp = new LinkedHashMap<>();
        byOp.put("read", outcomeCounts(attempts, OpType.READ));
        byOp.put("write", outcomeCounts(attempts, OpType.WRITE));
        byOp.put("all", outcomeCounts(attempts, null));
        return byOp;
    }

    // Every outcome is listed, zeros included, so a missing category never looks like "not measured"
    private static Map<String, Long> outcomeCounts(List<AttemptRecord> attempts, OpType type) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Outcome outcome : Outcome.values()) {
            counts.put(outcome.summaryName(), attempts.stream()
                    .filter(a -> type == null || a.operation() == type)
                    .filter(a -> a.outcome() == outcome)
                    .count());
        }
        return counts;
    }

    private static Map<String, OpLatency> latencies(List<AttemptRecord> attempts) {
        Map<String, OpLatency> byOp = new LinkedHashMap<>();
        byOp.put("read", latency(attempts, OpType.READ));
        byOp.put("write", latency(attempts, OpType.WRITE));
        return byOp;
    }

    private static OpLatency latency(List<AttemptRecord> attempts, OpType type) {
        long[] all = attempts.stream().filter(a -> a.operation() == type)
                .mapToLong(AttemptRecord::latencyNs).toArray();
        long[] ok = attempts.stream().filter(a -> a.operation() == type && a.outcome() == Outcome.OK)
                .mapToLong(AttemptRecord::latencyNs).toArray();
        return new OpLatency(LatencyStats.of(all), LatencyStats.of(ok));
    }

    private static Stale staleness(List<AttemptRecord> attempts) {
        List<AttemptRecord> reads = attempts.stream().filter(a -> a.operation() == OpType.READ).toList();
        long stale = count(reads, Staleness.STALE);
        long fresh = count(reads, Staleness.FRESH);
        long judged = stale + fresh;
        long staleNotFound = reads.stream()
                .filter(a -> a.stale() == Staleness.STALE && a.outcome() == Outcome.NOT_FOUND).count();
        long inflight = reads.stream().filter(AttemptRecord::inflightWriteAtStart).count();
        long staleInflight = reads.stream()
                .filter(a -> a.inflightWriteAtStart() && a.stale() == Staleness.STALE).count();
        return new Stale(reads.size(), judged, stale, fresh,
                count(reads, Staleness.NO_REFERENCE), count(reads, Staleness.NOT_JUDGED),
                staleNotFound, judged == 0 ? null : (double) stale / judged, inflight, staleInflight,
                staleByNode(reads));
    }

    private static Map<String, NodeStale> staleByNode(List<AttemptRecord> reads) {
        Map<String, long[]> counts = new TreeMap<>();
        for (AttemptRecord a : reads) {
            if (a.stale() != Staleness.STALE && a.stale() != Staleness.FRESH) {
                continue;
            }
            String node = a.coordinatorNode() == null ? UNATTRIBUTED : a.coordinatorNode();
            long[] c = counts.computeIfAbsent(node, k -> new long[2]);
            c[0]++;
            if (a.stale() == Staleness.STALE) {
                c[1]++;
            }
        }
        Map<String, NodeStale> byNode = new LinkedHashMap<>();
        counts.forEach((node, c) -> byNode.put(node, new NodeStale(c[0], c[1])));
        return byNode;
    }

    private static long count(List<AttemptRecord> reads, Staleness verdict) {
        return reads.stream().filter(a -> a.stale() == verdict).count();
    }

    private static NodeDistribution nodeDistribution(List<AttemptRecord> attempts) {
        Map<String, Map<String, Long>> target = new LinkedHashMap<>();
        Map<String, Map<String, Long>> coordinator = new LinkedHashMap<>();
        for (OpType type : OpType.values()) {
            Map<String, Long> targets = new TreeMap<>();
            Map<String, Long> coordinators = new TreeMap<>();
            for (AttemptRecord a : attempts) {
                if (a.operation() != type) {
                    continue;
                }
                targets.merge(a.targetNode(), 1L, Long::sum);
                if (a.coordinatorNode() != null) {
                    coordinators.merge(a.coordinatorNode(), 1L, Long::sum);
                }
            }
            target.put(type.csvName(), targets);
            coordinator.put(type.csvName(), coordinators);
        }
        return new NodeDistribution(target, coordinator);
    }
}
