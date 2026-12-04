package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

/** Step 5: all five coordinators write the same key at once. No deadlock, and everyone converges. */
class Step5ConcurrencyTest {

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)  // a deadlock shows up as this timeout
    void concurrentCoordinatorsFinishAndConverge() throws Exception {
        for (int round = 0; round < 20; round++) {
            TestCluster cluster = new TestCluster();
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(TestCluster.IDS.size());
            try {
                List<Future<VersionedValue>> futures = new ArrayList<>();
                for (String id : TestCluster.IDS) {
                    futures.add(pool.submit(() -> {
                        start.await();
                        return cluster.node(id).write(new WriteRequest("hot", "from-" + id));
                    }));
                }
                start.countDown();

                List<VersionedValue> acks = new ArrayList<>();
                for (Future<VersionedValue> f : futures) acks.add(f.get(5, TimeUnit.SECONDS));

                VersionedValue winner = acks.stream().max(VersionedValue.ORDER).orElseThrow();
                for (String id : TestCluster.IDS) {
                    assertEquals(winner, cluster.stores.get(id).get("hot").orElseThrow(),
                        "round " + round + ": node " + id + " diverged");
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void sequentialWritesGetStrictlyIncreasingVersions() {
        TestCluster cluster = new TestCluster();
        List<Long> versions = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String coordinator = TestCluster.IDS.get(i % 5);
            versions.add(cluster.node(coordinator).write(new WriteRequest("k", "v" + i)).version());
        }
        List<Long> sorted = versions.stream().sorted(Comparator.naturalOrder()).distinct().toList();
        assertEquals(sorted, versions);
        assertEquals(10L, versions.get(9));
    }
}
