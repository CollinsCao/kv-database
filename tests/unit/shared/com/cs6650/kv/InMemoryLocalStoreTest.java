package com.cs6650.kv;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryLocalStoreTest {
    private final LocalStore store = new InMemoryLocalStore();

    private static VersionedValue value(String key, String body, long version, String writer, String operation) {
        return new VersionedValue(key, body, version, writer, operation);
    }

    private static VersionedValue value(String body, long version) {
        return value("key", body, version, "n1", "op-" + version);
    }

    @Test
    void missingKeyIsEmptyAndEmptyValueIsStored() {
        assertTrue(store.get("missing").isEmpty());
        VersionedValue empty = value("", 1);
        assertTrue(store.applyIfNewer(empty));
        assertEquals(empty, store.get("key").orElseThrow());
    }

    @Test
    void duplicateAndOlderValuesDoNotOverwrite() {
        VersionedValue latest = value("latest", 3);
        assertTrue(store.applyIfNewer(latest));
        assertFalse(store.applyIfNewer(latest));
        assertFalse(store.applyIfNewer(value("old", 2)));
        assertEquals(latest, store.get("key").orElseThrow());
    }

    @Test
    void equalVersionsUseDeterministicMetadataOrder() {
        VersionedValue first = value("key", "a", 4, "n1", "op-z");
        VersionedValue winner = value("key", "b", 4, "n2", "op-a");
        assertTrue(store.applyIfNewer(first));
        assertTrue(store.applyIfNewer(winner));
        assertFalse(store.applyIfNewer(first));
        assertEquals(winner, store.get("key").orElseThrow());
    }

    @Test
    void reservationStartsAtOneAndAdvancesPastObservedValues() {
        assertEquals(1, store.reserveNextVersion("key"));
        assertEquals(2, store.reserveNextVersion("key"));
        assertTrue(store.applyIfNewer(value("remote", 8)));
        assertEquals(9, store.reserveNextVersion("key"));
    }

    @Test
    void losingTupleStillAdvancesObservedClock() {
        VersionedValue metadataWinner = value("key", "winner", 7, "n9", "z");
        VersionedValue metadataLoser = value("key", "loser", 7, "n1", "a");
        store.applyIfNewer(metadataWinner);
        assertFalse(store.applyIfNewer(metadataLoser));
        assertEquals(8, store.reserveNextVersion("key"));
    }

    @Test
    void versionsAreIndependentPerKey() {
        assertEquals(1, store.reserveNextVersion("a"));
        assertEquals(2, store.reserveNextVersion("a"));
        assertEquals(1, store.reserveNextVersion("b"));
    }

    @Test
    void invalidInputsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> store.get(""));
        assertThrows(IllegalArgumentException.class, () -> store.get(null));
        assertThrows(IllegalArgumentException.class, () -> store.reserveNextVersion(""));
        assertThrows(IllegalArgumentException.class, () -> store.applyIfNewer(null));
    }

    @Test
    void versionOverflowFailsInsteadOfWrapping() {
        store.applyIfNewer(value("max", Long.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> store.reserveNextVersion("key"));
    }

    @Test
    void concurrentReservationsAreUniqueAndGapFree() throws Exception {
        int threads = 12;
        int each = 500;
        Set<Long> versions = ConcurrentHashMap.newKeySet();
        runConcurrently(threads, () -> {
            for (int i = 0; i < each; i++) {
                assertTrue(versions.add(store.reserveNextVersion("hot")));
            }
        });
        assertEquals(threads * each, versions.size());
        assertEquals(1L, versions.stream().mapToLong(Long::longValue).min().orElseThrow());
        assertEquals((long) threads * each, versions.stream().mapToLong(Long::longValue).max().orElseThrow());
    }

    @Test
    void concurrentApplyAndGetRetainTheMaximum() throws Exception {
        int writers = 10;
        int each = 300;
        runConcurrently(writers, () -> {
            long thread = Thread.currentThread().getId();
            for (int i = 1; i <= each; i++) {
                store.applyIfNewer(value("hot", "v", i, "n" + thread, "op-" + i));
                store.get("hot");
            }
        });
        assertEquals(each, store.get("hot").orElseThrow().version());
    }

    private static void runConcurrently(int threads, ThrowingRunnable task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                task.run();
                return null;
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        for (Future<?> future : futures) {
            future.get();
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
