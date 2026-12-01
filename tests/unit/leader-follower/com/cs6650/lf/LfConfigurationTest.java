package com.cs6650.lf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LfConfigurationTest {

    private LfConfiguration validLeader(int writeQuorum, int readQuorum) {
        LfConfiguration c = new LfConfiguration();
        c.setNodeId("n1");
        c.setRole("leader");
        c.setNodeCount(5);
        c.setLeaderUrl("http://lf1:8080");
        c.setFollowerUrls(List.of(
            "http://lf2:8080", "http://lf3:8080", "http://lf4:8080", "http://lf5:8080"));
        c.setWriteQuorumSize(writeQuorum);
        c.setReadQuorumSize(readQuorum);
        c.setWriteDelayMs(200);
        c.setReadDelayMs(50);
        return c;
    }

    @Test
    void validLeaderConfiguration() {
        assertEquals("leader", validLeader(5, 1).validate().getRole());
    }

    @Test
    void validFollowerConfiguration() {
        LfConfiguration c = validLeader(5, 1);
        c.setNodeId("n2");
        c.setRole("follower");
        c.validate();
    }

    @Test
    void validFormalQuorumConfigurations() {
        validLeader(5, 1).validate();
        validLeader(1, 5).validate();
        validLeader(3, 3).validate();
        validLeader(1, 1).validate();
    }

    @Test
    void invalidRoleIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setRole("replica");
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void invalidNodeIdIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setNodeId("n6");
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void invalidNodeCountIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setNodeCount(3);
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void missingRequiredUrlsAreRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setLeaderUrl(null);
        assertThrows(IllegalStateException.class, c::validate);

        c = validLeader(5, 1);
        c.setFollowerUrls(List.of());
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void invalidUrlIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setLeaderUrl("not-a-url");
        assertThrows(IllegalStateException.class, c::validate);

        c = validLeader(5, 1);
        c.setFollowerUrls(List.of("ftp://lf2:8080", "http://lf3:8080", "http://lf4:8080", "http://lf5:8080"));
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void duplicateFollowerUrlIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setFollowerUrls(List.of(
            "http://lf2:8080", "http://lf2:8080", "http://lf4:8080", "http://lf5:8080"));
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void leaderUrlCannotBeUsedAsFollowerUrl() {
        LfConfiguration c = validLeader(5, 1);
        c.setFollowerUrls(List.of(
            "http://lf1:8080", "http://lf3:8080", "http://lf4:8080", "http://lf5:8080"));
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void incorrectFollowerCardinalityIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setFollowerUrls(List.of("http://lf2:8080", "http://lf3:8080"));
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void unsupportedQuorumCombinationIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setWriteQuorumSize(5);
        c.setReadQuorumSize(5);
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void negativeWriteDelayIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setWriteDelayMs(-1);
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void negativeReadDelayIsRejected() {
        LfConfiguration c = validLeader(5, 1);
        c.setReadDelayMs(-1);
        assertThrows(IllegalStateException.class, c::validate);
    }

    @Test
    void defaultDelaysArePreserved() {
        LfConfiguration c = new LfConfiguration();
        c.setNodeId("n1");
        c.setRole("leader");
        c.setNodeCount(5);
        c.setLeaderUrl("http://lf1:8080");
        c.setFollowerUrls(List.of(
            "http://lf2:8080", "http://lf3:8080", "http://lf4:8080", "http://lf5:8080"));
        c.setWriteQuorumSize(5);
        c.setReadQuorumSize(1);
        c.validate();
        assertEquals(200, c.getWriteDelayMs());
        assertEquals(50, c.getReadDelayMs());
    }

    @Test
    void followerUrlOrderingIsPreserved() {
        List<String> followers = List.of(
            "https://lf5.example:8443", "http://lf2:8080", "https://lf4.example", "http://lf3:8080");
        LfConfiguration c = validLeader(5, 1);
        c.setFollowerUrls(followers);
        c.validate();
        assertEquals(followers, c.getFollowerUrls());
    }

    @Test
    void actualSpringEnvironmentBinding() {
        new ApplicationContextRunner()
            .withBean(LfConfiguration.class)
            .withPropertyValues(
                "NODE_ID=n1",
                "ROLE=leader",
                "NODE_COUNT=5",
                "LEADER_URL=http://lf1:8080",
                "FOLLOWER_URLS=http://lf2:8080,http://lf3:8080,http://lf4:8080,http://lf5:8080",
                "WRITE_QUORUM_SIZE=5",
                "READ_QUORUM_SIZE=1",
                "WRITE_DELAY_MS=200",
                "READ_DELAY_MS=50")
            .run(context -> {
                LfConfiguration c = context.getBean(LfConfiguration.class);
                c.validate();
                assertEquals("n1", c.getNodeId());
                assertEquals("leader", c.getRole());
                assertEquals(5, c.getNodeCount());
                assertEquals(200, c.getWriteDelayMs());
                assertEquals(50, c.getReadDelayMs());
            });
    }

    @Test
    void leaderAndFollowerNodeRolesAreMappedToTopology() {
        LfConfiguration leader = validLeader(5, 1);
        leader.validate();

        LfConfiguration follower = validLeader(5, 1);
        follower.setNodeId("n2"); follower.setRole("follower"); follower.validate();

        follower.setNodeId("n1");
        assertThrows(IllegalStateException.class, follower::validate);

        leader.setNodeId("n5");
        assertThrows(IllegalStateException.class, leader::validate);
    }
}
