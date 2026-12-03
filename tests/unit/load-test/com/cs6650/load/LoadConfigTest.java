package com.cs6650.load;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LoadConfigTest {

    private static final String FIVE_LF_NODES =
            "http://localhost:8081,http://localhost:8082,http://localhost:8083,http://localhost:8084,http://localhost:8085";

    private static String[] lf(String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--run-id", "lf-r1-w5-w10", "--database", "leader-follower",
                "--nodes", FIVE_LF_NODES, "--leader", "http://localhost:8081",
                "--r", "1", "--w", "5", "--write-percent", "10", "--requests", "1000"));
        args.addAll(Arrays.asList(extra));
        return args.toArray(String[]::new);
    }

    private static String[] ll(String nodes, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--run-id", "ll-r1-w5-w50", "--database", "leaderless", "--nodes", nodes,
                "--r", "1", "--w", "5", "--write-percent", "50", "--requests", "200"));
        args.addAll(Arrays.asList(extra));
        return args.toArray(String[]::new);
    }

    // Returns a copy of args with an existing flag's value replaced
    private static String[] with(String[] args, String flag, String value) {
        String[] copy = args.clone();
        int i = Arrays.asList(copy).indexOf(flag);
        assertTrue(i >= 0, flag + " is not in the base arguments");
        copy[i + 1] = value;
        return copy;
    }

    private static void assertRejected(String expectedMessagePart, String... args) {
        UsageException e = assertThrows(UsageException.class, () -> LoadConfig.parse(args));
        assertTrue(e.getMessage().contains(expectedMessagePart),
                () -> "message '" + e.getMessage() + "' should mention '" + expectedMessagePart + "'");
    }

    @Test
    void leaderFollowerRunGetsDocumentedDefaults() {
        LoadConfig c = LoadConfig.parse(lf());
        assertEquals("lf-r1-w5-w10", c.runId());
        assertEquals(Database.LEADER_FOLLOWER, c.database());
        assertEquals(5, c.nodes().size());
        assertEquals(URI.create("http://localhost:8081"), c.leader());
        assertEquals(5, c.n());
        assertEquals(1, c.r());
        assertEquals(5, c.w());
        assertEquals(64, c.threads());
        assertEquals(10, c.hotKeys());
        assertEquals(42L, c.seed());
        assertEquals(Duration.ofSeconds(30), c.timeout());
        assertTrue(c.warmup());
        assertEquals(200, c.writeDelayMs());
        assertEquals(50, c.readDelayMs());
        assertEquals("unknown", c.commit());
        assertEquals("unknown", c.image());
        assertEquals(Path.of("tmp/results/lf-r1-w5-w10"), c.output());
    }

    @Test
    void writeAndReadCountsAreExact() {
        LoadConfig c = LoadConfig.parse(lf());
        assertEquals(100, c.writeCount());
        assertEquals(900, c.readCount());
    }

    @Test
    void allMatrixRatiosAreExactAtAMultipleOfOneHundred() {
        for (int percent : new int[]{1, 10, 50, 90}) {
            LoadConfig c = LoadConfig.parse(with(lf(), "--write-percent", String.valueOf(percent)));
            assertEquals(percent * 10, c.writeCount());
            assertEquals(1000 - percent * 10, c.readCount());
        }
    }

    @Test
    void ratioThatCannotBeExactIsRejected() {
        assertRejected("whole number of writes", with(with(lf(), "--requests", "150"), "--write-percent", "1"));
    }

    @Test
    void equalsFormAndOverridesAreAccepted() {
        LoadConfig c = LoadConfig.parse(lf("--threads=8", "--hot-keys=3", "--seed=-7", "--timeout-ms", "500",
                "--warmup=false", "--commit", "abc123", "--image=sha256:def", "--output", "/tmp/out"));
        assertEquals(8, c.threads());
        assertEquals(3, c.hotKeys());
        assertEquals(-7L, c.seed());
        assertEquals(Duration.ofMillis(500), c.timeout());
        assertFalse(c.warmup());
        assertEquals("abc123", c.commit());
        assertEquals("sha256:def", c.image());
        assertEquals(Path.of("/tmp/out"), c.output());
    }

    @Test
    void trailingSlashesAreNormalizedAway() {
        LoadConfig c = LoadConfig.parse(ll("http://alb.example.com/"));
        assertEquals(List.of(URI.create("http://alb.example.com")), c.nodes());
    }

    @Test
    void leaderlessAcceptsTheAlbAloneOrAllNodes() {
        assertEquals(1, LoadConfig.parse(ll("http://alb.example.com")).nodes().size());
        String local = "http://localhost:8091,http://localhost:8092,http://localhost:8093,http://localhost:8094,http://localhost:8095";
        LoadConfig c = LoadConfig.parse(ll(local));
        assertEquals(5, c.nodes().size());
        assertNull(c.leader());
    }

    @Test
    void leaderlessRejectsOtherNodeCounts() {
        assertRejected("ALB alone or all 5", ll("http://localhost:8091,http://localhost:8092"));
    }

    @Test
    void leaderlessRejectsALeader() {
        assertRejected("only to leader-follower", ll("http://alb.example.com", "--leader", "http://alb.example.com"));
    }

    @Test
    void leaderlessIsFixedAtR1W5() {
        assertRejected("fixed at R=1 and W=N=5", with(ll("http://alb.example.com"), "--w", "3"));
    }

    @Test
    void leaderFollowerNeedsAllNodesAndALeaderAmongThem() {
        assertRejected("all 5 node origins", with(lf(), "--nodes",
                "http://localhost:8081,http://localhost:8082,http://localhost:8083,http://localhost:8084"));
        assertRejected("is not one of --nodes", with(lf(), "--leader", "http://localhost:9999"));

        List<String> noLeader = new ArrayList<>(List.of(lf()));
        int i = noLeader.indexOf("--leader");
        noLeader.remove(i);
        noLeader.remove(i);
        assertRejected("needs --leader", noLeader.toArray(String[]::new));
    }

    @Test
    void quorumLargerThanNIsRejected() {
        assertRejected("--r must be between 1 and 5", with(lf(), "--r", "6"));
    }

    @Test
    void requiredArgumentsAreReported() {
        assertRejected("--run-id is required");
        assertRejected("--requests is required", "--run-id", "x", "--database", "leaderless",
                "--nodes", "http://alb", "--r", "1", "--w", "5", "--write-percent", "50");
    }

    @Test
    void malformedArgumentsAreRejected() {
        assertRejected("unknown option --thread", lf("--thread", "8"));
        assertRejected("--seed is given more than once", lf("--seed", "1", "--seed", "2"));
        assertRejected("needs a value", lf("--seed"));
        assertRejected("unexpected argument", lf("extra"));
        assertRejected("must be an integer", lf("--threads", "many"));
        assertRejected("must be true or false", lf("--warmup", "yes"));
        assertRejected("leader-follower or leaderless", with(lf(), "--database", "raft"));
        assertRejected("--run-id may contain only", with(lf(), "--run-id", "../escape"));
        assertRejected("--write-percent must be between 0 and 100", with(lf(), "--write-percent", "101"));
    }

    @Test
    void originsMustBeBareHttpUrls() {
        assertRejected("needs origins like", ll("localhost:8091"));
        assertRejected("needs origins like", ll("ftp://alb.example.com"));
        assertRejected("needs origins like", ll("http://alb.example.com/kv"));
        assertRejected("lists http://a:1 more than once", with(with(lf(), "--nodes",
                "http://a:1,http://a:1,http://b:1,http://c:1,http://d:1"), "--leader", "http://a:1"));
    }
}
