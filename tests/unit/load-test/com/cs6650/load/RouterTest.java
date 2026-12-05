package com.cs6650.load;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RouterTest {

    private static final List<URI> NODES = List.of(
            URI.create("http://n1:8080"), URI.create("http://n2:8080"), URI.create("http://n3:8080"),
            URI.create("http://n4:8080"), URI.create("http://n5:8080"));
    private static final URI LEADER = NODES.get(0);

    private static Operation read(String key) {
        return new Operation(0, key, OpType.READ, null);
    }

    private static Operation write(String key) {
        return new Operation(0, key, OpType.WRITE, "v");
    }

    @Test
    void leaderFollowerSendsEveryWriteToTheLeader() {
        Router router = new Router.LeaderFollower(LEADER, NODES);
        for (int i = 0; i < 20; i++) {
            assertEquals(LEADER, router.target(write("hot-" + i)));
        }
    }

    @Test
    void leaderFollowerReadsCycleOverAllNodesUnaffectedByWrites() {
        Router router = new Router.LeaderFollower(LEADER, NODES);
        List<URI> readTargets = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            router.target(write("hot-1")); // writes do not advance the read rotation
            readTargets.add(router.target(read("hot-1"))); // the same key still rotates: no stickiness
        }
        List<URI> expected = new ArrayList<>(NODES);
        expected.addAll(NODES);
        assertEquals(expected, readTargets);
    }

    @Test
    void leaderFollowerRejectsALeaderOutsideTheNodes() {
        assertThrows(IllegalArgumentException.class,
                () -> new Router.LeaderFollower(URI.create("http://elsewhere:1"), NODES));
    }

    @Test
    void leaderlessCyclesReadsAndWritesTogetherOverTheNodes() {
        Router router = new Router.Leaderless(NODES);
        List<URI> targets = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            targets.add(router.target(i % 2 == 0 ? write("hot-1") : read("hot-1")));
        }
        assertEquals(NODES, targets);
    }

    @Test
    void leaderlessWithAnAlbSendsEverythingThere() {
        URI alb = URI.create("http://alb.example.com");
        Router router = new Router.Leaderless(List.of(alb));
        assertEquals(alb, router.target(write("hot-1")));
        assertEquals(alb, router.target(read("hot-2")));
    }

    @Test
    void forConfigPicksTheRouterForTheDatabase() {
        String nodes = "http://n1:8080,http://n2:8080,http://n3:8080,http://n4:8080,http://n5:8080";
        LoadConfig lf = LoadConfig.parse("--run-id", "x", "--database", "leader-follower", "--nodes", nodes,
                "--leader", "http://n3:8080", "--r", "1", "--w", "5", "--write-percent", "50", "--requests", "100");
        assertEquals(URI.create("http://n3:8080"), Router.forConfig(lf).target(write("hot-1")));
        LoadConfig ll = LoadConfig.parse("--run-id", "x", "--database", "leaderless", "--nodes", nodes,
                "--r", "1", "--w", "5", "--write-percent", "50", "--requests", "100");
        Router llRouter = Router.forConfig(ll);
        assertEquals(NODES.get(0), llRouter.target(write("hot-1")));
        assertEquals(NODES.get(1), llRouter.target(write("hot-1")), "LL writes rotate, they have no leader");
    }

    @Test
    void concurrentReadsSpreadExactlyEvenly() throws Exception {
        Router router = new Router.LeaderFollower(LEADER, NODES);
        Map<URI, AtomicInteger> counts = new ConcurrentHashMap<>();
        int threads = 10;
        int perThread = 1_000;
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                go.await();
                for (int i = 0; i < perThread; i++) {
                    counts.computeIfAbsent(router.target(read("hot-1")), u -> new AtomicInteger()).incrementAndGet();
                }
                return null;
            });
        }
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(5, counts.size());
        counts.forEach((node, n) -> assertEquals(2_000, n.get(), node.toString()));
    }
}
