package com.cs6650.load;

import java.util.concurrent.atomic.AtomicLong;

/** A test clock: nanoTime returns whatever was last set, or ticks by one per call if ticking. */
final class FakeClock implements Clock {
    private final AtomicLong nanos = new AtomicLong();
    private final AtomicLong millis = new AtomicLong(1_700_000_000_000L);
    private final boolean ticking;

    private FakeClock(boolean ticking) {
        this.ticking = ticking;
    }

    /** Returns the set time until it is changed. */
    static FakeClock manual() {
        return new FakeClock(false);
    }

    /** Every nanoTime call returns a new, strictly larger value, even across threads. */
    static FakeClock ticking() {
        return new FakeClock(true);
    }

    void setNanos(long value) {
        nanos.set(value);
    }

    void setMillis(long value) {
        millis.set(value);
    }

    @Override
    public long nanoTime() {
        return ticking ? nanos.incrementAndGet() : nanos.get();
    }

    @Override
    public long epochMillis() {
        return millis.get();
    }
}
