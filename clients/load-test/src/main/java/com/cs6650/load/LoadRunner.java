package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs one experiment: the optional warmup, then the timed operations on a fixed pool of workers.
 *
 * Workers take operations in sequence order from a shared counter and record each request in
 * their own list, so recording needs no locks; the lists are merged after every worker finishes.
 * Nothing is retried and every request produces exactly one AttemptRecord, failures included.
 * A worker that throws (a client bug, not a failed request) aborts the run with an exception.
 */
public final class LoadRunner {

    /** The warmup: one write per key before the timed run, not part of attempts.csv. */
    public record Warmup(boolean enabled, int writes, int ok) {
        @JsonProperty("failed")
        public int failed() {
            return writes - ok;
        }
    }

    /**
     * @param attempts         every timed request, ordered by request_id
     * @param startedAtEpochMs wall-clock time when the timed run began
     * @param wallNanos        from before the workers start until all have finished
     */
    public record Result(List<AttemptRecord> attempts, Warmup warmup, long startedAtEpochMs, long wallNanos) {}

    private record Exchange(HttpOutcome http, long endNs, Classified classified) {}

    private final LoadConfig config;
    private final KvTransport transport;
    private final Router router;
    private final Clock clock;
    private final List<String> keys;
    private final KeyTimeline timeline;
    private final StalenessOracle oracle;
    private final AtomicInteger completed = new AtomicInteger();

    public LoadRunner(LoadConfig config, KvTransport transport, Router router, Clock clock) {
        this.config = config;
        this.transport = transport;
        this.router = router;
        this.clock = clock;
        this.keys = WorkloadGenerator.hotKeys(config.hotKeys());
        this.timeline = new KeyTimeline(keys, clock);
        this.oracle = new StalenessOracle(keys);
    }

    /** Timed requests finished so far, for progress reporting from another thread. */
    public int completed() {
        return completed.get();
    }

    public Result run() throws InterruptedException {
        List<Operation> operations =
                WorkloadGenerator.generate(config.writeCount(), config.readCount(), keys, config.seed());
        Warmup warmup = config.warmup() ? warmup() : new Warmup(false, 0, 0);

        AtomicInteger next = new AtomicInteger();
        AtomicInteger workerNumber = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(config.threads(),
                task -> new Thread(task, "worker-" + workerNumber.incrementAndGet()));
        List<Future<List<AttemptRecord>>> workers = new ArrayList<>(config.threads());
        int expectedPerWorker = operations.size() / config.threads() + 1;

        long startedAtEpochMs = clock.epochMillis();
        long runStartNs = clock.nanoTime();
        try {
            for (int t = 0; t < config.threads(); t++) {
                workers.add(pool.submit(() -> {
                    List<AttemptRecord> log = new ArrayList<>(expectedPerWorker);
                    int i;
                    while ((i = next.getAndIncrement()) < operations.size()) {
                        log.add(execute(operations.get(i), runStartNs));
                        completed.incrementAndGet();
                    }
                    return log;
                }));
            }
            List<AttemptRecord> attempts = new ArrayList<>(operations.size());
            for (Future<List<AttemptRecord>> worker : workers) {
                attempts.addAll(worker.get());
            }
            long wallNanos = clock.nanoTime() - runStartNs;
            attempts.sort(Comparator.comparingLong(AttemptRecord::requestId));
            return new Result(List.copyOf(attempts), warmup, startedAtEpochMs, wallNanos);
        } catch (ExecutionException e) {
            throw new IllegalStateException("a worker failed; the run is incomplete", e.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    // Sequential, before the timed run: gives every key an acknowledged reference.
    // It does not touch the timeline, so each key's first timed operation still has a blank gap.
    private Warmup warmup() {
        int ok = 0;
        List<Operation> writes = WorkloadGenerator.warmup(keys);
        for (Operation write : writes) {
            if (write(write, router.target(write)).classified().outcome() == Outcome.OK) {
                ok++;
            }
        }
        return new Warmup(true, writes.size(), ok);
    }

    private AttemptRecord execute(Operation op, long runStartNs) {
        KeyTimeline.Start start = timeline.start(op.key(), op.type());
        long startEpochMs = clock.epochMillis();
        // Snapshot before this request's own beginWrite, so a write does not count itself as in flight
        StalenessOracle.ReadSnapshot snapshot = oracle.beginRead(op.key());
        URI target = router.target(op);

        Exchange exchange = op.type() == OpType.WRITE ? write(op, target) : read(op, target);
        Classified classified = exchange.classified();
        Staleness stale = op.type() == OpType.READ ? judge(snapshot, classified) : null;

        return new AttemptRecord(
                config.runId(), op.requestId(), op.key(), op.type(), target.toString(),
                classified.reply() == null ? null : classified.reply().nodeId(),
                startEpochMs, start.startNs() - runStartNs, exchange.endNs() - runStartNs,
                exchange.http().status(),
                classified.reply() == null ? null : classified.reply().tuple(),
                snapshot.reference(), stale, start.previousType(), start.gapNs(), snapshot.inflightWrite(),
                classified.outcome(), classified.error());
    }

    private Exchange write(Operation op, URI target) {
        oracle.beginWrite(op.key());
        VersionedValue acknowledged = null;
        try {
            HttpOutcome http = transport.put(target, op.key(), op.value());
            long endNs = clock.nanoTime();
            Classified classified = Classified.of(OpType.WRITE, op.key(), op.value(), http);
            if (classified.outcome() == Outcome.OK) {
                acknowledged = classified.reply().tuple();
            }
            return new Exchange(http, endNs, classified);
        } finally {
            // Always ends the in-flight write, even if the transport threw
            oracle.endWrite(op.key(), acknowledged);
        }
    }

    private Exchange read(Operation op, URI target) {
        HttpOutcome http = transport.get(target, op.key());
        long endNs = clock.nanoTime();
        return new Exchange(http, endNs, Classified.of(OpType.READ, op.key(), null, http));
    }

    private static Staleness judge(StalenessOracle.ReadSnapshot snapshot, Classified classified) {
        return switch (classified.outcome()) {
            case OK -> StalenessOracle.judge(snapshot, 200, classified.reply().tuple());
            case NOT_FOUND -> StalenessOracle.judge(snapshot, 404, null);
            default -> Staleness.NOT_JUDGED;
        };
    }
}
