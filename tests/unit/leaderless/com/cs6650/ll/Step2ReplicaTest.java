package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.cs6650.kv.VersionedValue;

/** Step 2: receiving a replica applies the supplied tuple as-is and never fans out again. */
class Step2ReplicaTest {
    private final TestCluster cluster = new TestCluster();

    @Test
    void appliesSuppliedVersionWithoutReassigning() {
        VersionedValue v7 = new VersionedValue("k", "seven", 7, "n1", "op-1");
        cluster.node("n2").applyReplica(v7);
        assertEquals(v7, cluster.stores.get("n2").get("k").orElseThrow());
    }

    @Test
    void waitsOneWriteDelayAndDoesNotReplicateFurther() {
        cluster.node("n2").applyReplica(new VersionedValue("k", "v", 1, "n1", "op-1"));
        assertEquals(1, cluster.delays.get("n2").writes.get());
        assertTrue(cluster.replicateCalls.isEmpty(), "a replica must not start another replication round");
    }

    @Test
    void olderValueCannotOverwriteNewer() {
        VersionedValue newer = new VersionedValue("k", "new", 5, "n1", "op-5");
        cluster.node("n2").applyReplica(newer);
        cluster.node("n2").applyReplica(new VersionedValue("k", "old", 4, "n3", "op-4"));
        assertEquals(newer, cluster.stores.get("n2").get("k").orElseThrow());
    }

    @Test
    void equalVersionsResolveTheSameWayOnEveryNode() {
        VersionedValue fromN1 = new VersionedValue("k", "a", 2, "n1", "op-a");
        VersionedValue fromN4 = new VersionedValue("k", "b", 2, "n4", "op-b");
        cluster.node("n2").applyReplica(fromN1);
        cluster.node("n2").applyReplica(fromN4);
        cluster.node("n3").applyReplica(fromN4);
        cluster.node("n3").applyReplica(fromN1);
        // writer_id "n4" > "n1", so both nodes keep fromN4 regardless of arrival order.
        assertEquals(fromN4, cluster.stores.get("n2").get("k").orElseThrow());
        assertEquals(fromN4, cluster.stores.get("n3").get("k").orElseThrow());
    }
}
