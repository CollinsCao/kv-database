package com.cs6650.load;

/** Time sources, injectable so tests can control them. */
public interface Clock {
    /** Monotonic time for latencies and gaps; only differences are meaningful. */
    long nanoTime();

    /** Wall-clock time, for start_epoch_ms only. */
    long epochMillis();

    Clock SYSTEM = new Clock() {
        @Override
        public long nanoTime() {
            return System.nanoTime();
        }

        @Override
        public long epochMillis() {
            return System.currentTimeMillis();
        }
    };
}
