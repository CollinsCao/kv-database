package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

/** Step 3: the coordinator assigns the version, replicates to all 4 peers in order, then writes locally. */
class Step3WriteTest {
    private final TestCluster cluster = new TestCluster();

    @Test
    void anyNodeCanCoordinateAndStampsItsOwnId() {
        VersionedValue written = cluster.node("n3").write(new WriteRequest("k", "v"));
        assertEquals("n3", written.writer_id());
        assertEquals(1, written.version());
    }

    @Test
    void versionsIncreasePerKeyAcrossCoordinators() {
        assertEquals(1, cluster.node("n1").write(new WriteRequest("k", "a")).version());
        assertEquals(2, cluster.node("n2").write(new WriteRequest("k", "b")).version());
        assertEquals(1, cluster.node("n2").write(new WriteRequest("other", "x")).version());
    }

    @Test
    void replicatesSequentiallyToAllFourPeersInConfiguredOrder() {
        cluster.node("n3").write(new WriteRequest("k", "v"));
        assertEquals(List.of("n3->n1", "n3->n2", "n3->n4", "n3->n5"), cluster.replicateCalls);
    }

    @Test
    void afterAcknowledgementAllFiveNodesHoldTheSameTuple() {
        VersionedValue written = cluster.node("n2").write(new WriteRequest("k", "v"));
        for (String id : TestCluster.IDS) {
            assertEquals(written, cluster.stores.get(id).get("k").orElseThrow(), "node " + id);
        }
    }

    @Test
    void everyNodePaysExactlyOneWriteDelay() {
        cluster.node("n1").write(new WriteRequest("k", "v"));
        for (String id : TestCluster.IDS) {
            assertEquals(1, cluster.delays.get(id).writes.get(), "node " + id);
        }
    }

    @Test
    void coordinatorWritesLocallyOnlyAfterLastPeer() {
        cluster.beforeDeliver = (to, value) -> {
            if (to.equals("n5")) {
                assertTrue(cluster.stores.get("n1").get("k").isEmpty(),
                    "coordinator must not apply locally before the peers are done");
            }
        };
        cluster.node("n1").write(new WriteRequest("k", "v"));
        assertTrue(cluster.stores.get("n1").get("k").isPresent());
    }

    @Test
    void peerFailureBecomesDependencyExceptionAndStopsPropagation() {
        cluster.failingPeers.add("n3");
        assertThrows(LlExceptions.DependencyException.class,
            () -> cluster.node("n1").write(new WriteRequest("k", "v")));

        assertEquals(List.of("n1->n2", "n1->n3"), cluster.replicateCalls, "stop at the first failed peer");
        assertTrue(cluster.stores.get("n2").get("k").isPresent(), "already-applied peers are not rolled back");
        assertTrue(cluster.stores.get("n1").get("k").isEmpty(), "coordinator did not finish its local write");
    }
}
