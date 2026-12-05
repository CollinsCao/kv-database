package com.cs6650.lf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

class LeaderFollowerWriteReadTest {

    private LfConfiguration config(int w, int r) {
        LfConfiguration c = new LfConfiguration();
        c.setNodeId("n1"); c.setRole("leader"); c.setNodeCount(5);
        c.setLeaderUrl("http://lf1:8080");
        c.setFollowerUrls(List.of("http://lf2:8080","http://lf3:8080","http://lf4:8080","http://lf5:8080"));
        c.setWriteQuorumSize(w); c.setReadQuorumSize(r); c.validate(); return c;
    }

    @Test
    void w1AcknowledgesAfterLeaderAndReplicatesSequentiallyInBackground() throws Exception {
        LfConfiguration c = config(1, 1); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class); AtomicInteger starts = new AtomicInteger();
        when(store.reserveNextVersion("k")).thenAnswer(a -> (long) starts.incrementAndGet());
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-1", coordinator);

        VersionedValue reply = service.write(new WriteRequest("k", "v"));
        verify(store).applyIfNewer(reply); verify(delay).awaitWriteDelay();
        verify(peers, times(4)).replicate(anyString(), any(VersionedValue.class));
        InOrder order = inOrder(peers);
        for (String origin : c.getFollowerUrls()) order.verify(peers).replicate(origin, reply);
        coordinator.close();
    }

    @Test
    void w3AcknowledgesAfterTwoRequiredFollowersAndLeader() throws Exception {
        LfConfiguration c = config(3, 3); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class); when(store.reserveNextVersion("k")).thenReturn(1L);
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-3", coordinator);

        VersionedValue reply = service.write(new WriteRequest("k", "v"));
        assertEquals(1L, reply.version()); verify(store).applyIfNewer(reply);
        verify(peers, times(4)).replicate(anyString(), any(VersionedValue.class));
        InOrder order = inOrder(peers);
        order.verify(peers).replicate("http://lf2:8080", reply);
        order.verify(peers).replicate("http://lf3:8080", reply);
        coordinator.close();
    }

    @Test
    void w5AcknowledgesAfterAllFourFollowersAndLeader() throws Exception {
        LfConfiguration c = config(5, 1); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class); when(store.reserveNextVersion("k")).thenReturn(1L);
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-5", coordinator);

        VersionedValue reply = service.write(new WriteRequest("k", "v"));
        assertEquals("n1", reply.writer_id()); assertEquals("op-5", reply.operation_id());
        verify(store).applyIfNewer(reply); verify(peers, times(4)).replicate(anyString(), any(VersionedValue.class));
        coordinator.close();
    }

    @Test
    void requiredReplicaFailureReturns503() throws Exception {
        LfConfiguration c = config(3, 3); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class); when(store.reserveNextVersion("k")).thenReturn(1L);
        doThrow(new java.io.IOException("failed")).when(peers).replicate(eq("http://lf2:8080"), org.mockito.ArgumentMatchers.<VersionedValue>any());
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-3", new OrderedReplicationCoordinator());

        assertThrows(LfExceptions.DependencyException.class, () -> service.write(new WriteRequest("k", "v")));
    }

    @Test
    void repeatedWritesIncrementVersionsAndRemainOrdered() throws Exception {
        LfConfiguration c = config(1, 1); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class); AtomicInteger version = new AtomicInteger();
        when(store.reserveNextVersion("k")).thenAnswer(a -> (long) version.incrementAndGet());
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op", coordinator);

        assertEquals(1L, service.write(new WriteRequest("k", "v1")).version());
        assertEquals(2L, service.write(new WriteRequest("k", "v2")).version());
        coordinator.close();
    }

    @Test
    void r3QueriesExactlyThreeFollowersAndExcludesLeader() throws Exception {
        LfConfiguration c = config(3, 3); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        when(peers.localRead("http://lf2:8080", "k")).thenReturn(Optional.empty());
        when(peers.localRead("http://lf3:8080", "k")).thenReturn(Optional.of(new VersionedValue("k","a",2,"n1","o2")));
        when(peers.localRead("http://lf4:8080", "k")).thenReturn(Optional.of(new VersionedValue("k","b",1,"n1","o1")));
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op", new OrderedReplicationCoordinator());

        assertEquals("a", service.read("k").orElseThrow().value());
        verify(peers, never()).localRead("http://lf5:8080", "k");
        verify(peers, never()).localRead("http://lf1:8080", "k");
        verify(delay).awaitReadDelay();
    }

    @Test
    void r5ReadsLocalLeaderAndAllFourFollowers() throws Exception {
        LfConfiguration c = config(1, 5); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        when(store.get("k")).thenReturn(Optional.of(new VersionedValue("k","leader",3,"n1","o3")));
        for (int i = 2; i <= 5; i++) {
            when(peers.localRead("http://lf"+i+":8080", "k")).thenReturn(Optional.empty());
        }
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op", new OrderedReplicationCoordinator());

        assertEquals("leader", service.read("k").orElseThrow().value());
        verify(peers, times(4)).localRead(anyString(), anyString());
        verify(delay).awaitReadDelay();
    }

    @Test
    void r1ReadNeverQueriesPeer() throws Exception {
        LfConfiguration c = config(1, 1); LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class); when(store.get("k")).thenReturn(Optional.empty());
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op", new OrderedReplicationCoordinator());

        assertTrue(service.read("k").isEmpty());
        verify(peers, never()).localRead(anyString(), anyString());
        verify(delay).awaitReadDelay();
    }

    @Test
    void followerPublicReadForwardsForRGreaterThanOne() throws Exception {
        LfConfiguration c = config(1, 5); c.setNodeId("n2"); c.setRole("follower"); c.validate();
        LocalStore store = mock(LocalStore.class); PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        VersionedValue value = new VersionedValue("k","v",2,"n1","op2");
        when(peers.publicRead("http://lf1:8080", "k")).thenReturn(Optional.of(value));
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op", new OrderedReplicationCoordinator());

        assertEquals(value, service.read("k").orElseThrow());
        verify(delay).awaitReadDelay();
        verify(peers).publicRead("http://lf1:8080", "k");
    }

    @Test
    void concurrentSameKeyWritesPreserveReservedVersionAndEnqueueOrder() throws Exception {
        LfConfiguration c = config(1, 1);
        LocalStore store = mock(LocalStore.class);
        PeerTransport peers = mock(PeerTransport.class);
        DelaySupport delay = mock(DelaySupport.class);
        AtomicInteger reserved = new AtomicInteger();
        when(store.reserveNextVersion("k")).thenAnswer(a -> (long) reserved.incrementAndGet());
        OrderedReplicationCoordinator coordinator = new OrderedReplicationCoordinator();
        LeaderFollowerService service = new LeaderFollowerService(store, peers, c, delay,
            () -> "op-" + reserved.get(), coordinator);

        java.util.concurrent.CopyOnWriteArrayList<VersionedValue> propagated = new java.util.concurrent.CopyOnWriteArrayList<>();
        CountDownLatch propagatedCalls = new CountDownLatch(8);
        org.mockito.Mockito.doAnswer(invocation -> {
            propagated.add(invocation.getArgument(1));
            propagatedCalls.countDown();
            return null;
        }).when(peers).replicate(anyString(), any(VersionedValue.class));

        ExecutorService threads = java.util.concurrent.Executors.newFixedThreadPool(2);
        Future<VersionedValue> a = threads.submit(() -> service.write(new WriteRequest("k", "a")));
        Future<VersionedValue> b = threads.submit(() -> service.write(new WriteRequest("k", "b")));

        VersionedValue first = a.get(3, TimeUnit.SECONDS);
        VersionedValue second = b.get(3, TimeUnit.SECONDS);
        assertTrue(first.version() == 1 || first.version() == 2);
        assertTrue(second.version() == 1 || second.version() == 2);
        assertTrue(first.version() != second.version());

        assertTrue(propagatedCalls.await(3, TimeUnit.SECONDS));
        for (int i = 0; i < 4; i++) assertEquals(1L, propagated.get(i).version());
        for (int i = 4; i < 8; i++) assertEquals(2L, propagated.get(i).version());

        threads.shutdownNow();
        coordinator.close();
    }
}
