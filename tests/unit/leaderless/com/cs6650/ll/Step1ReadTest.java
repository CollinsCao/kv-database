package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.cs6650.kv.VersionedValue;

/** Step 1: R=1 reads are local-only and cost exactly one 50 ms read delay. */
class Step1ReadTest {
    private final TestCluster cluster = new TestCluster();

    @Test
    void missingKeyReturnsEmpty() {
        assertTrue(cluster.node("n1").read("nope").isEmpty());
    }

    @Test
    void readReturnsThisNodesOwnValue() {
        VersionedValue stored = new VersionedValue("k", "v", 3, "n2", "op-x");
        cluster.stores.get("n1").applyIfNewer(stored);

        assertEquals(stored, cluster.node("n1").read("k").orElseThrow());
        assertTrue(cluster.node("n2").read("k").isEmpty(), "n2 never received it, so it must not see it");
    }

    @Test
    void readWaitsOnceAndNeverContactsPeers() {
        cluster.node("n1").read("k");
        assertEquals(1, cluster.delays.get("n1").reads.get());
        assertEquals(0, cluster.delays.get("n1").writes.get());
        assertTrue(cluster.replicateCalls.isEmpty());
    }

    @Test
    void emptyStringIsAValidValue() {
        cluster.stores.get("n1").applyIfNewer(new VersionedValue("k", "", 1, "n1", "op-1"));
        assertEquals("", cluster.node("n1").read("k").orElseThrow().value());
    }

    @Test
    void localReadBehavesLikeRead() {
        VersionedValue stored = new VersionedValue("k", "v", 1, "n1", "op-1");
        cluster.stores.get("n4").applyIfNewer(stored);
        assertEquals(stored, cluster.node("n4").localRead("k").orElseThrow());
    }
}
