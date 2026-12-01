package com.cs6650.lf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

class LeaderFollowerLocalOperationsTest {

    private LfConfiguration leaderConfig() {
        LfConfiguration c = new LfConfiguration();
        c.setNodeId("n1"); c.setRole("leader"); c.setNodeCount(5);
        c.setLeaderUrl("http://lf1:8080");
        c.setFollowerUrls(List.of("http://lf2:8080","http://lf3:8080","http://lf4:8080","http://lf5:8080"));
        c.setWriteQuorumSize(1); c.setReadQuorumSize(1); c.validate(); return c;
    }

    @Test
    void followerWriteIsRejectedBeforeStoreOrDelay() throws Exception {
        LfConfiguration c = leaderConfig(); c.setNodeId("n2"); c.setRole("follower"); c.validate();
        LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-1", new OrderedReplicationCoordinator());

        assertThrows(LfExceptions.NotLeaderException.class,
            () -> service.write(new WriteRequest("k", "v")));
        verify(store, never()).reserveNextVersion("k");
        verify(delay, never()).awaitWriteDelay();
    }

    @Test
    void localReadAppliesOneDelayAndPreservesEmptyValue() throws Exception {
        LfConfiguration c = leaderConfig();
        LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        VersionedValue value = new VersionedValue("k", "", 1, "n1", "op-1");
        when(store.get("k")).thenReturn(Optional.of(value));
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-1", new OrderedReplicationCoordinator());

        assertEquals(value, service.localRead("k").orElseThrow());
        verify(delay).awaitReadDelay();
        verify(peers, never()).localRead(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void replicaReceiptAppliesOneWriteDelayAndNoReservation() throws Exception {
        LfConfiguration c = leaderConfig();
        LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "new-id", new OrderedReplicationCoordinator());
        VersionedValue value = new VersionedValue("k", "v", 7, "n1", "op-7");

        service.applyReplica(value);
        verify(delay).awaitWriteDelay();
        verify(store).applyIfNewer(value);
        verify(store, never()).reserveNextVersion("k");
    }
}
