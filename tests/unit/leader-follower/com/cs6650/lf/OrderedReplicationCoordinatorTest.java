package com.cs6650.lf;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class OrderedReplicationCoordinatorTest {

    @Test
    void sameKeyTasksRunSerially() throws Exception {
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximumActive = new AtomicInteger();

        OrderedReplicationCoordinator.Submission first = coordinator.submit("k", ack -> {
            int now = active.incrementAndGet();
            maximumActive.accumulateAndGet(now, Math::max);
            firstStarted.countDown();
            releaseFirst.await(2, TimeUnit.SECONDS);
            active.decrementAndGet();
            ack.complete(null);
        });

        assertTrue(firstStarted.await(1, TimeUnit.SECONDS));
        OrderedReplicationCoordinator.Submission second = coordinator.submit("k", ack -> {
            int now = active.incrementAndGet();
            maximumActive.accumulateAndGet(now, Math::max);
            active.decrementAndGet();
            ack.complete(null);
        });

        releaseFirst.countDown();
        first.completion().get(2, TimeUnit.SECONDS);
        second.completion().get(2, TimeUnit.SECONDS);
        assertEqualsOne(maximumActive);
        coordinator.close();
    }

    @Test
    void differentKeysProgressIndependently() throws Exception {
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);

        OrderedReplicationCoordinator.Submission a = coordinator.submit("a", ack -> {
            aStarted.countDown();
            releaseA.await(2, TimeUnit.SECONDS);
            ack.complete(null);
        });
        assertTrue(aStarted.await(1, TimeUnit.SECONDS));

        OrderedReplicationCoordinator.Submission b = coordinator.submit("b", ack -> ack.complete(null));
        b.acknowledgment().get(1, TimeUnit.SECONDS);
        assertFalse(a.completion().isDone());

        releaseA.countDown();
        a.completion().get(2, TimeUnit.SECONDS);
        coordinator.close();
    }

    private static void assertEqualsOne(AtomicInteger value) {
        if (value.get() != 1) throw new AssertionError("maximum active lane task was " + value.get());
    }
}
