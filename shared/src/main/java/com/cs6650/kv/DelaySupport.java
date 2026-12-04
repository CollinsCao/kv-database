package com.cs6650.kv;

import java.time.Duration;
import java.util.Objects;

/** Injectable read/write delay support; storage primitives themselves never sleep. */
public final class DelaySupport {
    public static final Duration DEFAULT_WRITE_DELAY = Duration.ofMillis(200);
    public static final Duration DEFAULT_READ_DELAY = Duration.ofMillis(50);

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final Duration writeDelay;
    private final Duration readDelay;
    private final Sleeper sleeper;

    public DelaySupport(Duration writeDelay, Duration readDelay, Sleeper sleeper) {
        this.writeDelay = requireNonnegative(writeDelay, "writeDelay");
        this.readDelay = requireNonnegative(readDelay, "readDelay");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public static DelaySupport defaults() {
        return new DelaySupport(DEFAULT_WRITE_DELAY, DEFAULT_READ_DELAY,
                duration -> Thread.sleep(duration.toMillis()));
    }

    public void awaitWrite() throws InterruptedException {
        sleeper.sleep(writeDelay);
    }

    public void awaitRead() throws InterruptedException {
        sleeper.sleep(readDelay);
    }

    public Duration writeDelay() {
        return writeDelay;
    }

    public Duration readDelay() {
        return readDelay;
    }

    private static Duration requireNonnegative(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (duration.isNegative()) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
        return duration;
    }
}
