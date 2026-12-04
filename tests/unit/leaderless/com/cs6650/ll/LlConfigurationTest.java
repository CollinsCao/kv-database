package com.cs6650.ll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Already passing: configuration is provided as part of the skeleton. */
class LlConfigurationTest {
    private static final List<String> PEERS =
        List.of("http://ll2:8080", "http://ll3:8080", "http://ll4:8080", "http://ll5:8080");

    @Test
    void readsComposeStyleEnvironment() {
        MockEnvironment env = new MockEnvironment()
            .withProperty("NODE_ID", "n1").withProperty("NODE_COUNT", "5")
            .withProperty("PEER_URLS", String.join(",", PEERS))
            .withProperty("WRITE_QUORUM_SIZE", "5").withProperty("READ_QUORUM_SIZE", "1");
        LlConfiguration c = LlConfiguration.fromEnvironment(env);
        assertEquals("n1", c.nodeId());
        assertEquals(PEERS, c.peerUrls());
        assertEquals(200, c.writeDelayMs());
        assertEquals(50, c.readDelayMs());
    }

    @Test
    void rejectsWrongPeerCount() {
        assertThrows(IllegalStateException.class, () -> new LlConfiguration("n1", PEERS.subList(0, 3), 200, 50));
    }

    @Test
    void rejectsDuplicatePeers() {
        List<String> dup = List.of("http://ll2:8080", "http://ll2:8080", "http://ll4:8080", "http://ll5:8080");
        assertThrows(IllegalStateException.class, () -> new LlConfiguration("n1", dup, 200, 50));
    }

    @Test
    void rejectsUnknownNodeId() {
        assertThrows(IllegalStateException.class, () -> new LlConfiguration("n9", PEERS, 200, 50));
    }

    @Test
    void rejectsQuorumOtherThanW5R1() {
        MockEnvironment env = new MockEnvironment()
            .withProperty("NODE_ID", "n1").withProperty("PEER_URLS", String.join(",", PEERS))
            .withProperty("WRITE_QUORUM_SIZE", "3");
        assertThrows(IllegalStateException.class, () -> LlConfiguration.fromEnvironment(env));
    }
}
