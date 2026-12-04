package com.cs6650.ll;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import com.cs6650.kv.VersionedValue;

/**
 * Five LeaderlessService instances wired together in memory. "Replicating" to a peer just
 * calls that peer's applyReplica on the same thread, like a blocking HTTP call would.
 * No sleeping: delays are counted instead, so tests run in milliseconds.
 */
final class TestCluster {
    static final List<String> IDS = List.of("n1", "n2", "n3", "n4", "n5");

    final Map<String, LeaderlessService> nodes = new LinkedHashMap<>();
    final Map<String, FakeLocalStore> stores = new LinkedHashMap<>();
    final Map<String, CountingDelays> delays = new LinkedHashMap<>();
    /** Every replicate call in order: "from->to". */
    final List<String> replicateCalls = Collections.synchronizedList(new ArrayList<>());
    /** Peers that should fail with IOException when contacted. */
    final Set<String> failingPeers = ConcurrentHashMap.newKeySet();
    /** Optional hook run just before a peer applies a replica (target id, value). */
    volatile BiConsumer<String, VersionedValue> beforeDeliver = (id, v) -> {};

    private final AtomicInteger opIds = new AtomicInteger();

    TestCluster() {
        for (String id : IDS) {
            List<String> peers = IDS.stream().filter(p -> !p.equals(id)).map(TestCluster::url).toList();
            LlConfiguration config = new LlConfiguration(id, peers, 200, 50);
            FakeLocalStore store = new FakeLocalStore();
            CountingDelays d = new CountingDelays();
            stores.put(id, store);
            delays.put(id, d);
            nodes.put(id, new LeaderlessService(config, store, transportFor(id), d,
                () -> "op-" + opIds.incrementAndGet()));
        }
    }

    static String url(String id) {
        return "http://" + id + ":8080";
    }

    static String idOf(String url) {
        return url.substring("http://".length(), url.lastIndexOf(':'));
    }

    LeaderlessService node(String id) {
        return nodes.get(id);
    }

    long replicateCallsFrom(String from) {
        return replicateCalls.stream().filter(c -> c.startsWith(from + "->")).count();
    }

    private PeerTransport transportFor(String from) {
        return (peerUrl, value) -> {
            String to = idOf(peerUrl);
            replicateCalls.add(from + "->" + to);
            if (failingPeers.contains(to)) throw new IOException("simulated outage of " + to);
            beforeDeliver.accept(to, value);
            nodes.get(to).applyReplica(value);
        };
    }

    /** Records how many times each delay was requested instead of sleeping. */
    static final class CountingDelays implements DelaySupport {
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();

        @Override public void awaitWriteDelay() { writes.incrementAndGet(); }
        @Override public void awaitReadDelay() { reads.incrementAndGet(); }
    }
}
