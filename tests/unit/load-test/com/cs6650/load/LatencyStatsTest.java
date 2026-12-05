package com.cs6650.load;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The first three cases are carried over from Assignment 2 client2's LatencyStatsTest. */
class LatencyStatsTest {

    private static long ms(long millis) {
        return millis * 1_000_000;
    }

    @Test
    void oneToHundredMs() {
        long[] latencies = new long[100];
        for (int i = 0; i < 100; i++) {
            latencies[99 - i] = ms(i + 1); // unsorted on purpose
        }
        LatencyStats stats = LatencyStats.of(latencies);
        assertEquals(100, stats.count());
        assertEquals(50.5, stats.meanMs(), 1e-9);
        assertEquals(50.5, stats.medianMs(), 1e-9); // even count: mean of 50 and 51
        assertEquals(95, stats.p95Ms(), 1e-9);
        assertEquals(99, stats.p99Ms(), 1e-9);
        assertEquals(100, stats.p999Ms(), 1e-9);
        assertEquals(1, stats.minMs(), 1e-9);
        assertEquals(100, stats.maxMs(), 1e-9);
    }

    @Test
    void oddCountMedianIsMiddleValue() {
        LatencyStats stats = LatencyStats.of(new long[]{ms(30), ms(10), ms(20)});
        assertEquals(20, stats.medianMs(), 1e-9);
        assertEquals(30, stats.p99Ms(), 1e-9);
    }

    @Test
    void percentilesAreNearestRank() {
        assertEquals(197_999, LatencyStats.nearestRankIndex(200_000, 990));
        assertEquals(0, LatencyStats.nearestRankIndex(1, 990));
        assertEquals(998, LatencyStats.nearestRankIndex(1_000, 999));
        assertEquals(999, LatencyStats.nearestRankIndex(1_001, 999));
        assertEquals(94, LatencyStats.nearestRankIndex(100, 950));
    }

    @Test
    void percentileRanksAreExactForEverySize() {
        // ceil(n * k / 1000) - 1, checked against exact rational arithmetic
        for (int n = 1; n <= 5_000; n++) {
            for (int perMille : new int[]{950, 990, 999}) {
                long numerator = (long) n * perMille;
                long expected = numerator / 1000 + (numerator % 1000 == 0 ? 0 : 1) - 1;
                assertEquals(expected, LatencyStats.nearestRankIndex(n, perMille), "n=" + n + " k=" + perMille);
            }
        }
    }

    @Test
    void longTailShowsInP999() {
        long[] latencies = new long[1_000];
        for (int i = 0; i < latencies.length; i++) {
            latencies[i] = ms(i < 998 ? 200 : 5_000);
        }
        LatencyStats stats = LatencyStats.of(latencies);
        assertEquals(200, stats.p99Ms(), 1e-9);
        assertEquals(5_000, stats.p999Ms(), 1e-9);
    }

    @Test
    void emptyInputHasNoStatistics() {
        assertNull(LatencyStats.of(new long[0]));
    }

    @Test
    void inputIsNotReordered() {
        long[] latencies = {ms(3), ms(1), ms(2)};
        LatencyStats.of(latencies);
        assertArrayEquals(new long[]{ms(3), ms(1), ms(2)}, latencies);
    }
}
