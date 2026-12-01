package com.cs6650.lf;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.cs6650.kv.VersionedValue;
import org.springframework.stereotype.Component;

/** Shared bounded executor with logical per-key serial lanes. */
@Component
public class OrderedReplicationCoordinator implements AutoCloseable {
    public static final int WORKER_COUNT = 8;
    public static final int QUEUE_CAPACITY = 64;

    @FunctionalInterface
    public interface LaneTask {
        void run(CompletableFuture<VersionedValue> acknowledgment) throws Exception;
    }

    private final ThreadPoolExecutor executor;
    private final ConcurrentHashMap<String, Lane> lanes = new ConcurrentHashMap<>();

    private final java.util.Set<CompletableFuture<VersionedValue>> outstandingAcknowledgments =
            ConcurrentHashMap.newKeySet();
    private final java.util.Set<CompletableFuture<Void>> outstandingCompletions =
            ConcurrentHashMap.newKeySet();

    public OrderedReplicationCoordinator() {
        BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
        AtomicInteger threadIds = new AtomicInteger();
        executor = new ThreadPoolExecutor(WORKER_COUNT, WORKER_COUNT,
            30, TimeUnit.SECONDS, queue,
            runnable -> {
                Thread thread = new Thread(runnable, "lf-replication-" + threadIds.incrementAndGet());
                thread.setDaemon(false);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    }

    /** Task is submitted while same-key reservation is held; HTTP waits happen outside lane locks. */
    public Submission submit(String key, LaneTask task) {
        CompletableFuture<VersionedValue> acknowledgment = new CompletableFuture<>();
        outstandingAcknowledgments.add(acknowledgment);
        acknowledgment.whenComplete((ignored, error) -> outstandingAcknowledgments.remove(acknowledgment));

        CompletableFuture<Void> completion;
        synchronized (lanes) {
            Lane lane = lanes.computeIfAbsent(key, ignored -> new Lane());
            CompletableFuture<Void> started = lane.tail;
            try {
                CompletableFuture<Void> raw = started.thenRunAsync(() -> {
                    try {
                        task.run(acknowledgment);
                    } catch (Throwable e) {
                        if (!acknowledgment.isDone()) {
                            acknowledgment.completeExceptionally(e);
                        }
                    }
                }, executor);
                raw.whenComplete((ignored, error) -> {
                    if (error != null && !acknowledgment.isDone()) {
                        acknowledgment.completeExceptionally(error);
                    }
                });
                completion = raw.exceptionally(e -> null);
                lane.tail = completion;
                outstandingCompletions.add(completion);
                completion.whenComplete((ignored, error) -> {
                    outstandingCompletions.remove(completion);
                    cleanup(key, lane);
                });
            } catch (RejectedExecutionException e) {
                acknowledgment.completeExceptionally(new LfExceptions.DependencyException("Replication executor rejected work", e));
                CompletableFuture<Void> rejectedCompletion = CompletableFuture.completedFuture(null);
                outstandingCompletions.add(rejectedCompletion);
                rejectedCompletion.whenComplete((ignored, error) -> {
                    outstandingCompletions.remove(rejectedCompletion);
                    cleanup(key, lane);
                });
                return new Submission(acknowledgment, rejectedCompletion);
            }
        }
        return new Submission(acknowledgment, completion);
    }

    private void cleanup(String key, Lane lane) {
        synchronized (lanes) {
            if (lane.tail.isDone() && lanes.get(key) == lane) {
                lanes.remove(key, lane);
            }
        }
    }

    public int queueSize() { return executor.getQueue().size(); }
    public int activeCount() { return executor.getActiveCount(); }

    @Override
    public void close() {
        for (CompletableFuture<VersionedValue> acknowledgment : outstandingAcknowledgments) {
            if (!acknowledgment.isDone()) {
                acknowledgment.completeExceptionally(new LfExceptions.DependencyException("Replication coordinator shutting down"));
            }
        }
        for (CompletableFuture<Void> completion : outstandingCompletions) {
            if (!completion.isDone()) {
                completion.completeExceptionally(new LfExceptions.DependencyException("Replication coordinator shutting down"));
            }
        }

        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        synchronized (lanes) {
            lanes.clear();
        }
    }

    public record Submission(CompletableFuture<VersionedValue> acknowledgment,
                             CompletableFuture<Void> completion) {}

    private static final class Lane {
        private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
    }
}
