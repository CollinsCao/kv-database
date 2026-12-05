package com.cs6650.load;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WorkloadGeneratorTest {

    private static final List<String> TEN_KEYS = WorkloadGenerator.hotKeys(10);

    private static long count(List<Operation> ops, OpType type) {
        return ops.stream().filter(op -> op.type() == type).count();
    }

    @Test
    void hotKeysAreNamedLikeTheContractExamples() {
        assertEquals(List.of("hot-1", "hot-2", "hot-3"), WorkloadGenerator.hotKeys(3));
        assertThrows(IllegalArgumentException.class, () -> WorkloadGenerator.hotKeys(0));
    }

    @Test
    void countsAreExactForEveryMatrixRatioAndTheExtremes() {
        for (int writes : new int[]{0, 10, 100, 500, 900, 1000}) {
            List<Operation> ops = WorkloadGenerator.generate(writes, 1000 - writes, TEN_KEYS, 1);
            assertEquals(1000, ops.size());
            assertEquals(writes, count(ops, OpType.WRITE));
            assertEquals(1000 - writes, count(ops, OpType.READ));
        }
    }

    @Test
    void sameSeedGivesTheSameSequence() {
        assertEquals(WorkloadGenerator.generate(300, 700, TEN_KEYS, 99),
                WorkloadGenerator.generate(300, 700, TEN_KEYS, 99));
    }

    @Test
    void differentSeedsGiveDifferentSequences() {
        assertNotEquals(WorkloadGenerator.generate(300, 700, TEN_KEYS, 1),
                WorkloadGenerator.generate(300, 700, TEN_KEYS, 2));
    }

    @Test
    void knownSeedGivesAStablePrefix() {
        // java.util.Random is specified exactly, so this prefix must never change between JVMs.
        // If it does, runs recorded with this seed can no longer be reproduced.
        List<Operation> ops = WorkloadGenerator.generate(5, 5, WorkloadGenerator.hotKeys(3), 42);
        StringBuilder shape = new StringBuilder();
        for (Operation op : ops) {
            shape.append(op.type() == OpType.WRITE ? 'W' : 'R').append(op.key().substring(4)).append(' ');
        }
        // Recorded from this implementation on 2026-12-03 (W = write, R = read, digit = hot-key number)
        assertEquals("W3 R3 W3 W1 R1 R3 R3 R1 W1 W2", shape.toString().trim());
    }

    @Test
    void requestIdsFollowExecutionOrder() {
        List<Operation> ops = WorkloadGenerator.generate(50, 50, TEN_KEYS, 7);
        for (int i = 0; i < ops.size(); i++) {
            assertEquals(i, ops.get(i).requestId());
        }
    }

    @Test
    void writesAreSpreadThroughTheRunNotBunchedAtTheStart() {
        List<Operation> ops = WorkloadGenerator.generate(500, 500, TEN_KEYS, 3);
        long writesInFirstHalf = count(ops.subList(0, 500), OpType.WRITE);
        long writesInSecondHalf = count(ops.subList(500, 1000), OpType.WRITE);
        assertTrue(writesInFirstHalf > 200 && writesInSecondHalf > 200,
                "writes " + writesInFirstHalf + " / " + writesInSecondHalf + " should be split roughly evenly");
    }

    @Test
    void everyOperationUsesAHotKeyAndEveryHotKeyIsUsedAboutEqually() {
        List<Operation> ops = WorkloadGenerator.generate(1000, 9000, TEN_KEYS, 5);
        Map<String, Integer> perKey = new HashMap<>();
        for (Operation op : ops) {
            assertTrue(TEN_KEYS.contains(op.key()), op.key());
            perKey.merge(op.key(), 1, Integer::sum);
        }
        assertEquals(10, perKey.size());
        // Expected 1000 each; a uniform choice stays well inside ±15%
        perKey.forEach((key, n) -> assertTrue(n > 850 && n < 1150, key + " used " + n + " times"));
    }

    @Test
    void operationsOnAKeyAreAboutKPositionsApart() {
        for (int keyCount : new int[]{1, 5, 10, 20}) {
            List<Operation> ops = WorkloadGenerator.generate(5000, 15000, WorkloadGenerator.hotKeys(keyCount), 11);
            Map<String, Long> lastPosition = new HashMap<>();
            long gapSum = 0;
            long gaps = 0;
            for (Operation op : ops) {
                Long previous = lastPosition.put(op.key(), op.requestId());
                if (previous != null) {
                    gapSum += op.requestId() - previous;
                    gaps++;
                }
            }
            double meanGap = (double) gapSum / gaps;
            assertEquals(keyCount, meanGap, keyCount * 0.1, "mean same-key gap with " + keyCount + " keys");
        }
    }

    @Test
    void readsFollowWritesOnTheSameKey() {
        // The interval plot needs read-after-write pairs; with 10% writes about 10% of reads should have one
        List<Operation> ops = WorkloadGenerator.generate(1000, 9000, TEN_KEYS, 13);
        Map<String, OpType> previousType = new HashMap<>();
        int readsAfterWrite = 0;
        for (Operation op : ops) {
            if (op.type() == OpType.READ && previousType.get(op.key()) == OpType.WRITE) {
                readsAfterWrite++;
            }
            previousType.put(op.key(), op.type());
        }
        assertTrue(readsAfterWrite > 700 && readsAfterWrite < 1100, "reads right after a write: " + readsAfterWrite);
    }

    @Test
    void writeValuesAreUniqueAndReadsHaveNone() {
        List<Operation> ops = WorkloadGenerator.generate(400, 600, TEN_KEYS, 17);
        Set<String> values = new HashSet<>();
        for (Operation op : ops) {
            if (op.type() == OpType.WRITE) {
                assertTrue(values.add(op.value()), "duplicate value " + op.value());
            } else {
                assertNull(op.value());
            }
        }
    }

    @Test
    void invalidCountsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> WorkloadGenerator.generate(-1, 10, TEN_KEYS, 1));
        assertThrows(IllegalArgumentException.class, () -> WorkloadGenerator.generate(1, 10, List.of(), 1));
    }

    @Test
    void warmupWritesEachKeyOnceWithNegativeIds() {
        List<Operation> warmup = WorkloadGenerator.warmup(WorkloadGenerator.hotKeys(3));
        assertEquals(List.of(
                new Operation(-1, "hot-1", OpType.WRITE, "warmup"),
                new Operation(-2, "hot-2", OpType.WRITE, "warmup"),
                new Operation(-3, "hot-3", OpType.WRITE, "warmup")), warmup);
    }
}
