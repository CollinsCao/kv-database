package com.cs6650.ll;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.core.env.Environment;

/**
 * Validated startup configuration for one Leaderless node.
 *
 * <p>Every Leaderless node is an equal coordinator, so the only node-specific settings are
 * its own id and the four other peers it replicates to. W=5/R=1 is fixed for this database.
 */
public record LlConfiguration(String nodeId, List<String> peerUrls, long writeDelayMs, long readDelayMs) {
    public static final int NODE_COUNT = 5;
    public static final int WRITE_QUORUM = 5;
    public static final int READ_QUORUM = 1;
    private static final Set<String> NODE_IDS = Set.of("n1", "n2", "n3", "n4", "n5");

    public LlConfiguration {
        peerUrls = peerUrls == null ? List.of() : List.copyOf(peerUrls);
        validate(nodeId, peerUrls, writeDelayMs, readDelayMs);
    }

    /** Reads the env variables listed in docs/development.md "Configuration handoff". */
    public static LlConfiguration fromEnvironment(Environment env) {
        requireEquals(env, "NODE_COUNT", String.valueOf(NODE_COUNT));
        requireEquals(env, "WRITE_QUORUM_SIZE", String.valueOf(WRITE_QUORUM));
        requireEquals(env, "READ_QUORUM_SIZE", String.valueOf(READ_QUORUM));
        String peers = env.getProperty("PEER_URLS", "");
        return new LlConfiguration(
            env.getProperty("NODE_ID"),
            peers.isBlank() ? List.of() : Arrays.stream(peers.split(",", -1)).map(String::trim).toList(),
            Long.parseLong(env.getProperty("WRITE_DELAY_MS", "200")),
            Long.parseLong(env.getProperty("READ_DELAY_MS", "50")));
    }

    private static void requireEquals(Environment env, String name, String expected) {
        String actual = env.getProperty(name);
        if (actual != null && !actual.trim().equals(expected)) {
            throw illegal(name + " must be " + expected + " for Leaderless, got " + actual);
        }
    }

    private static void validate(String nodeId, List<String> peerUrls, long writeDelayMs, long readDelayMs) {
        if (nodeId == null || !NODE_IDS.contains(nodeId)) throw illegal("NODE_ID must be one of n1..n5");
        if (peerUrls.size() != NODE_COUNT - 1) throw illegal("PEER_URLS must list exactly four other nodes");
        Set<String> seen = new HashSet<>();
        for (String url : peerUrls) {
            if (!seen.add(normalizeOrigin(url))) throw illegal("PEER_URLS contains a duplicate: " + url);
        }
        if (writeDelayMs < 0 || readDelayMs < 0) throw illegal("delays must be nonnegative");
    }

    private static String normalizeOrigin(String url) {
        try {
            URI uri = new URI(url);
            boolean http = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
            boolean hasPath = uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath());
            if (!http || uri.getHost() == null || hasPath || uri.getQuery() != null) {
                throw illegal("PEER_URLS entry must be an http(s) origin without a path: " + url);
            }
            return uri.getScheme().toLowerCase() + "://" + uri.getHost().toLowerCase() + ":" + uri.getPort();
        } catch (URISyntaxException e) {
            throw illegal("PEER_URLS entry is not a valid URL: " + url);
        }
    }

    private static IllegalStateException illegal(String message) {
        return new IllegalStateException("Invalid Leaderless configuration: " + message);
    }
}
