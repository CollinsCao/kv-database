package com.cs6650.lf;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.context.EnvironmentAware;

/** Strongly typed startup configuration for the Leader-Follower service. */
@ConfigurationProperties(prefix = "")
public class LfConfiguration implements InitializingBean, EnvironmentAware {
    private String nodeId;
    private String role;
    private int nodeCount;
    private String leaderUrl;
    private List<String> followerUrls = List.of();
    private int writeQuorumSize = 5;
    private int readQuorumSize = 1;
    private long writeDelayMs = 200;
    private long readDelayMs = 50;

    private Environment environment;

    @Override
    public void afterPropertiesSet() {
        applyExactEnvironmentVariables();
        validate();
    }

    private void applyExactEnvironmentVariables() {
        if (environment == null) return;
        String value;
        if ((value = environment.getProperty("NODE_ID")) != null) setNodeId(value);
        if ((value = environment.getProperty("ROLE")) != null) setRole(value);
        if ((value = environment.getProperty("NODE_COUNT")) != null) setNodeCount(Integer.parseInt(value));
        if ((value = environment.getProperty("LEADER_URL")) != null) setLeaderUrl(value);
        if ((value = environment.getProperty("FOLLOWER_URLS")) != null) setFOLLOWER_URLS(value);
        if ((value = environment.getProperty("WRITE_QUORUM_SIZE")) != null) setWriteQuorumSize(Integer.parseInt(value));
        if ((value = environment.getProperty("READ_QUORUM_SIZE")) != null) setReadQuorumSize(Integer.parseInt(value));
        if ((value = environment.getProperty("WRITE_DELAY_MS")) != null) setWriteDelayMs(Long.parseLong(value));
        if ((value = environment.getProperty("READ_DELAY_MS")) != null) setReadDelayMs(Long.parseLong(value));
    }

    public LfConfiguration validate() {
        if (nodeId == null || !Set.of("n1", "n2", "n3", "n4", "n5").contains(nodeId)) {
            throw illegal("NODE_ID must be one of n1 through n5");
        }
        if (!"leader".equals(role) && !"follower".equals(role)) {
            throw illegal("ROLE must be either leader or follower");
        }
        if (nodeCount != 5) {
            throw illegal("NODE_COUNT must equal 5");
        }
        if ("leader".equals(role) && !"n1".equals(nodeId)) {
            throw illegal("ROLE=leader requires NODE_ID=n1");
        }
        if ("follower".equals(role) && "n1".equals(nodeId)) {
            throw illegal("ROLE=follower cannot use NODE_ID=n1");
        }

        validateHttpOrigin("LEADER_URL", leaderUrl);
        if (followerUrls == null || followerUrls.size() != 4) {
            throw illegal("FOLLOWER_URLS must contain exactly four origins");
        }

        Set<String> origins = new HashSet<>();
        for (String followerUrl : followerUrls) {
            validateHttpOrigin("FOLLOWER_URLS", followerUrl);
            String normalized = normalizeOrigin(followerUrl);
            if (!origins.add(normalized)) {
                throw illegal("FOLLOWER_URLS contains duplicate origins");
            }
        }
        if (origins.contains(normalizeOrigin(leaderUrl))) {
            throw illegal("LEADER_URL must not duplicate a FOLLOWER_URLS origin");
        }

        if (!Set.of(List.of(5, 1), List.of(1, 5), List.of(3, 3), List.of(1, 1))
                .contains(List.of(writeQuorumSize, readQuorumSize))) {
            throw illegal("Unsupported quorum combination; use (5,1), (1,5), (3,3), or (1,1)");
        }
        if (writeDelayMs < 0) {
            throw illegal("WRITE_DELAY_MS must be nonnegative");
        }
        if (readDelayMs < 0) {
            throw illegal("READ_DELAY_MS must be nonnegative");
        }
        return this;
    }

    private static void validateHttpOrigin(String name, String value) {
        if (value == null || value.isBlank()) {
            throw illegal(name + " is required");
        }
        try {
            URI uri = new URI(value);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                throw illegal(name + " must use http or https");
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw illegal(name + " must contain a valid host");
            }
            if (uri.getRawUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                throw illegal(name + " must be an origin without credentials, query, or fragment");
            }
            if (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath())) {
                throw illegal(name + " must not contain a path");
            }
        } catch (URISyntaxException e) {
            throw illegal(name + " is invalid: " + value);
        }
    }

    private static String normalizeOrigin(String origin) {
        try {
            URI uri = new URI(origin);
            String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
            return uri.getScheme().toLowerCase() + "://" + uri.getHost().toLowerCase() + port;
        } catch (URISyntaxException e) {
            throw illegal("Invalid origin: " + origin);
        }
    }

    private static IllegalStateException illegal(String message) {
        return new IllegalStateException("Invalid Leader-Follower configuration: " + message);
    }

    public String getNodeId() { return nodeId; }
    public void setNodeId(String nodeId) { this.nodeId = nodeId; }

    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }

    public int getNodeCount() { return nodeCount; }
    public void setNodeCount(int nodeCount) { this.nodeCount = nodeCount; }

    public String getLeaderUrl() { return leaderUrl; }
    public void setLeaderUrl(String leaderUrl) { this.leaderUrl = leaderUrl; }

    public List<String> getFollowerUrls() { return followerUrls; }
    public void setFollowerUrls(List<String> followerUrls) {
        this.followerUrls = followerUrls == null ? List.of() : List.copyOf(followerUrls);
    }

    public int getWriteQuorumSize() { return writeQuorumSize; }
    public void setWriteQuorumSize(int writeQuorumSize) { this.writeQuorumSize = writeQuorumSize; }

    public int getReadQuorumSize() { return readQuorumSize; }
    public void setReadQuorumSize(int readQuorumSize) { this.readQuorumSize = readQuorumSize; }

    public long getWriteDelayMs() { return writeDelayMs; }
    public void setWriteDelayMs(long writeDelayMs) { this.writeDelayMs = writeDelayMs; }

    public long getReadDelayMs() { return readDelayMs; }
    public void setReadDelayMs(long readDelayMs) { this.readDelayMs = readDelayMs; }

    // Environment-variable-name aliases. Canonical camel-case setters remain
    // available for normal Spring configuration properties binding.
    public void setNODE_ID(String nodeId) { setNodeId(nodeId); }
    public void setROLE(String role) { setRole(role); }
    public void setNODE_COUNT(int nodeCount) { setNodeCount(nodeCount); }
    public void setLEADER_URL(String leaderUrl) { setLeaderUrl(leaderUrl); }
    public void setFOLLOWER_URLS(String followerUrls) {
        setFollowerUrls(followerUrls == null ? List.of() : java.util.Arrays.stream(followerUrls.split(",", -1))
            .map(String::trim)
            .toList());
    }
    public void setWRITE_QUORUM_SIZE(int writeQuorumSize) { setWriteQuorumSize(writeQuorumSize); }
    public void setREAD_QUORUM_SIZE(int readQuorumSize) { setReadQuorumSize(readQuorumSize); }
    public void setWRITE_DELAY_MS(long writeDelayMs) { setWriteDelayMs(writeDelayMs); }
    public void setREAD_DELAY_MS(long readDelayMs) { setReadDelayMs(readDelayMs); }

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }
}
