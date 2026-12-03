package com.cs6650.load;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class KeyTimelineTest {

    private static final List<String> KEYS = List.of("hot-1", "hot-2");

    @Test
    void firstOperationOnAKeyHasBlankGapFields() {
        FakeClock clock = FakeClock.manual();
        KeyTimeline timeline = new KeyTimeline(KEYS, clock);
        clock.setNanos(1_000);
        KeyTimeline.Start start = timeline.start("hot-1", OpType.WRITE);
        assertEquals(1_000, start.startNs());
        assertNull(start.previousType());
        assertNull(start.gapNs(), "first observation must be blank, not 0");
    }

    @Test
    void gapIsMeasuredFromThePreviousStartOnTheSameKeyOnly() {
        FakeClock clock = FakeClock.manual();
        KeyTimeline timeline = new KeyTimeline(KEYS, clock);
        clock.setNanos(1_000);
        timeline.start("hot-1", OpType.WRITE);
        clock.setNanos(1_200);
        timeline.start("hot-2", OpType.READ);
        clock.setNanos(1_500);
        KeyTimeline.Start read = timeline.start("hot-1", OpType.READ);
        assertEquals(OpType.WRITE, read.previousType());
        assertEquals(500L, read.gapNs());
        clock.setNanos(1_500);
        KeyTimeline.Start sameInstant = timeline.start("hot-1", OpType.WRITE);
        assertEquals(OpType.READ, sameInstant.previousType());
        assertEquals(0L, sameInstant.gapNs(), "a zero gap is a real measurement, distinct from blank");
    }

    @Test
    void unknownKeyIsRejected() {
        KeyTimeline timeline = new KeyTimeline(KEYS, FakeClock.manual());
        assertThrows(IllegalArgumentException.class, () -> timeline.start("cold", OpType.READ));
    }

    /**
     * Reproduces the race deterministically: while this operation is between reading the clock and
     * publishing its start, another worker starts an operation on the same key. The timestamp must be
     * taken again, so the gap is positive and points at the other worker's operation.
     */
    @Test
    void startThatLosesTheRaceRetakesItsTimestamp() {
        KeyTimeline[] timeline = new KeyTimeline[1];
        KeyTimeline.Start[] interloper = new KeyTimeline.Start[1];
        Clock racingClock = new Clock() {
            private int calls;

            @Override
            public long nanoTime() {
                calls++;
                if (calls == 1) {
                    return 100; // the first worker's original reading
                }
                if (calls == 2) {
                    return 105; // read by the interloper below
                }
                return 110; // the first worker's retry
            }

            @Override
            public long epochMillis() {
                return 0;
            }
        };
        timeline[0] = new KeyTimeline(KEYS, new Clock() {
            private boolean raced;

            @Override
            public long nanoTime() {
                long now = racingClock.nanoTime();
                if (!raced) {
                    raced = true;
                    interloper[0] = timeline[0].start("hot-1", OpType.WRITE);
                }
                return now;
            }

            @Override
            public long epochMillis() {
                return 0;
            }
        });

        KeyTimeline.Start start = timeline[0].start("hot-1", OpType.READ);

        assertEquals(105, interloper[0].startNs());
        assertNull(interloper[0].gapNs());
        assertEquals(110, start.startNs(), "the stale reading 100 must not be used");
        assertEquals(OpType.WRITE, start.previousType());
        assertEquals(5L, start.gapNs());
    }

    private record Observed(OpType type, KeyTimeline.Start start) {}

    @Test
    void concurrentStartsFormOneChainWithoutNegativeGaps() throws Exception {
        KeyTimeline timeline = new KeyTimeline(KEYS, FakeClock.ticking());
        int threads = 16;
        int perThread = 2_000;
        ConcurrentLinkedQueue<Observed> observed = new ConcurrentLinkedQueue<>();
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int t = 0; t < threads; t++) {
            OpType type = t % 2 == 0 ? OpType.READ : OpType.WRITE;
            pool.submit(() -> {
                go.await();
                for (int i = 0; i < perThread; i++) {
                    observed.add(new Observed(type, timeline.start("hot-1", type)));
                }
                return null;
            });
        }
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        List<Observed> chain = new ArrayList<>(observed);
        chain.sort(Comparator.comparingLong(o -> o.start().startNs()));
        assertEquals(threads * perThread, chain.size());
        assertNull(chain.get(0).start().gapNs());
        for (int i = 1; i < chain.size(); i++) {
            Observed previous = chain.get(i - 1);
            KeyTimeline.Start current = chain.get(i).start();
            assertNotNull(current.gapNs(), "only the first operation may have a blank gap");
            assertEquals(current.startNs() - previous.start().startNs(), current.gapNs());
            assertTrue(current.gapNs() > 0);
            assertEquals(previous.type(), current.previousType());
        }
    }
}
