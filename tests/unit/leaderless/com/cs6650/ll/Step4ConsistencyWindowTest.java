package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

/**
 * Step 4: the in-memory version of the PDF's Leaderless test. Latches freeze the write
 * halfway through propagation so the inconsistency window is observed deterministically
 * (the real-timing cluster version, LL-1, lives in tests/consistency/).
 */
class Step4ConsistencyWindowTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Test
    void readsDuringPropagationDisagreeThenAllAgreeAfterAck() throws Exception {
        TestCluster cluster = new TestCluster();
        cluster.node("n2").write(new WriteRequest("k", "old"));   // everyone has v1 "old"

        CountDownLatch reachedN4 = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        cluster.beforeDeliver = (to, value) -> {
            if (to.equals("n4") && value.value().equals("new")) {
                reachedN4.countDown();
                await(release);
            }
        };

        // Coordinator n1 replicates in order n2, n3, n4, n5. Freeze it just before n4.
        CompletableFuture<VersionedValue> pending =
            CompletableFuture.supplyAsync(() -> cluster.node("n1").write(new WriteRequest("k", "new")));
        assertTrue(reachedN4.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));

        assertEquals("new", cluster.node("n2").read("k").orElseThrow().value(), "already replicated");
        assertEquals("new", cluster.node("n3").read("k").orElseThrow().value(), "already replicated");
        assertEquals("old", cluster.node("n4").read("k").orElseThrow().value(), "inconsistency window");
        assertEquals("old", cluster.node("n5").read("k").orElseThrow().value(), "inconsistency window");
        assertEquals("old", cluster.node("n1").read("k").orElseThrow().value(), "coordinator writes itself last");

        release.countDown();
        VersionedValue ack = pending.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

        assertEquals(ack, cluster.node("n1").read("k").orElseThrow(), "coordinator consistent after ack");
        assertEquals(ack, cluster.node("n5").read("k").orElseThrow(), "other node consistent after ack");
    }

    @Test
    void firstWriteToAKeyIsAbsentOnPeersNotYetReached() throws Exception {
        TestCluster cluster = new TestCluster();
        CountDownLatch reachedN5 = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        cluster.beforeDeliver = (to, value) -> {
            if (to.equals("n5")) {
                reachedN5.countDown();
                await(release);
            }
        };

        CompletableFuture<VersionedValue> pending =
            CompletableFuture.supplyAsync(() -> cluster.node("n1").write(new WriteRequest("fresh", "v")));
        assertTrue(reachedN5.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));

        assertTrue(cluster.node("n5").read("fresh").isEmpty(), "would be HTTP 404");

        release.countDown();
        pending.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        assertTrue(cluster.node("n5").read("fresh").isPresent());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) throw new AssertionError("test latch timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
