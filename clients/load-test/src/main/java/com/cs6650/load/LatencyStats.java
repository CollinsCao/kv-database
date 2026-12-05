package com.cs6650.load;

import java.util.Arrays;

/**
 * Latency statistics in milliseconds, adapted from the Assignment 2 client2 LatencyStats.
 * Changes: p95 and p99.9 for the long tail, the input is copied rather than sorted in place,
 * an empty input gives null instead of failing (a 0% or 100% write run has no reads or writes),
 * and percentile ranks use integer arithmetic so no floating-point rounding can shift them.
 */
public record LatencyStats(
        int count, double meanMs, double medianMs, double p95Ms, double p99Ms, double p999Ms, double minMs, double maxMs) {

    /** Statistics over the given latencies in nanoseconds, or null if there are none. */
    public static LatencyStats of(long[] latencyNanos) {
        int n = latencyNanos.length;
        if (n == 0) {
            return null;
        }
        long[] sorted = latencyNanos.clone();
        Arrays.sort(sorted);
        double sum = 0;
        for (long latency : sorted) {
            sum += latency;
        }
        double median = n % 2 == 1
                ? toMs(sorted[n / 2])
                : (toMs(sorted[n / 2 - 1]) + toMs(sorted[n / 2])) / 2;
        return new LatencyStats(n, sum / n / 1e6, median,
                toMs(sorted[nearestRankIndex(n, 950)]),
                toMs(sorted[nearestRankIndex(n, 990)]),
                toMs(sorted[nearestRankIndex(n, 999)]),
                toMs(sorted[0]), toMs(sorted[n - 1]));
    }

    /**
     * Nearest-rank percentile index: the smallest value that at least perMille/1000 of the values
     * are at or below. Computed as ceil(n * perMille / 1000) - 1 in integers.
     */
    static int nearestRankIndex(int n, int perMille) {
        return (int) (((long) n * perMille + 999) / 1000) - 1;
    }

    private static double toMs(long nanos) {
        return nanos / 1e6;
    }
}
