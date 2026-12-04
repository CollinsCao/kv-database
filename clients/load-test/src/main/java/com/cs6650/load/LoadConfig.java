package com.cs6650.load;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One load run's settings, parsed and validated from the command line.
 *
 * Every value that summary.json reports as a fact about the run (database, N/R/W, delays,
 * commit, image) is passed in explicitly: the client cannot ask the servers for them,
 * so a guessed default would make the summary untrustworthy.
 *
 * @param leader the LF leader origin, one of {@code nodes}; null for Leaderless
 * @param nodes  LF: all N node origins (reads round-robin over them).
 *               LL: the ALB origin alone, or all N node origins for a local run without an ALB
 */
public record LoadConfig(
        String runId,
        Database database,
        List<URI> nodes,
        URI leader,
        int r,
        int w,
        int writePercent,
        int requests,
        int threads,
        int hotKeys,
        long seed,
        Duration timeout,
        boolean warmup,
        int writeDelayMs,
        int readDelayMs,
        String commit,
        String image,
        Path output) {

    public static final String USAGE = """
            Usage: java -jar app.jar --run-id ID --database leader-follower|leaderless
                     --nodes URL[,URL...] [--leader URL] --r R --w W
                     --write-percent P --requests COUNT [options]

            Required:
              --run-id ID          run_id from experiments/matrix.csv, e.g. lf-r1-w5-w10
              --database NAME      leader-follower or leaderless
              --nodes URLS         comma-separated origins, e.g. http://localhost:8081,...
                                   LF: all N nodes. LL: the ALB alone, or all N nodes
              --leader URL         LF only: the leader origin; must be one of --nodes
              --r R, --w W         read and write quorum sizes the cluster was started with
              --write-percent P    0..100; the rest are reads
              --requests COUNT     timed requests; COUNT * P must be divisible by 100

            Options (default):
              --threads T          concurrent workers (64)
              --hot-keys K         number of keys the workload uses (10)
              --seed S             workload seed (42)
              --timeout-ms MS      bound on each complete response (30000)
              --warmup true|false  write each key once before the timed run (true)
              --write-delay-ms MS  storage write delay the servers use, recorded only (200)
              --read-delay-ms MS   read delay the servers use, recorded only (50)
              --commit SHA         git commit of the servers, recorded only (unknown)
              --image ID           container image of the servers, recorded only (unknown)
              --output DIR         where attempts.csv and summary.json go (tmp/results/RUN_ID)

            Both --name value and --name=value work.
            """;

    private static final Set<String> FLAGS = Set.of(
            "run-id", "database", "nodes", "leader", "r", "w", "write-percent", "requests",
            "threads", "hot-keys", "seed", "timeout-ms", "warmup", "write-delay-ms", "read-delay-ms",
            "commit", "image", "output");

    // Used as a directory name, so keep it to characters that are safe everywhere
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9._-]+");

    /** Replicas in every cluster: the assignment fixes N = 5 (one leader and four followers). */
    public static final int N = 5;

    public LoadConfig {
        nodes = List.copyOf(nodes);
    }

    /** N, recorded in summary.json. */
    public int n() {
        return N;
    }

    /** Timed write requests: exactly requests * writePercent / 100. */
    public int writeCount() {
        return requests * writePercent / 100;
    }

    /** Timed read requests: the rest. */
    public int readCount() {
        return requests - writeCount();
    }

    /** Parses and validates the arguments, or throws UsageException saying what is wrong. */
    public static LoadConfig parse(String... args) {
        Map<String, String> values = toMap(args);

        String runId = required(values, "run-id");
        if (!RUN_ID.matcher(runId).matches()) {
            throw new UsageException("--run-id may contain only letters, digits, '.', '_' and '-', got '" + runId + "'");
        }
        Database database = Database.fromCliName(required(values, "database"));
        List<URI> nodes = parseOrigins(required(values, "nodes"));
        URI leader = values.containsKey("leader") ? parseOrigin(values.get("leader"), "--leader") : null;

        int r = intValue(values, "r", null, 1, N);
        int w = intValue(values, "w", null, 1, N);
        int writePercent = intValue(values, "write-percent", null, 0, 100);
        int requests = intValue(values, "requests", null, 1, Integer.MAX_VALUE / 100);
        if (requests * writePercent % 100 != 0) {
            throw new UsageException("--requests " + requests + " at --write-percent " + writePercent
                    + " does not give a whole number of writes; use a multiple of 100 requests");
        }
        int threads = intValue(values, "threads", 64, 1, 10_000);
        int hotKeys = intValue(values, "hot-keys", 10, 1, 1_000_000);
        long seed = longValue(values, "seed", 42L);
        Duration timeout = Duration.ofMillis(intValue(values, "timeout-ms", 30_000, 1, Integer.MAX_VALUE));
        boolean warmup = booleanValue(values, "warmup", true);
        int writeDelayMs = intValue(values, "write-delay-ms", 200, 0, Integer.MAX_VALUE);
        int readDelayMs = intValue(values, "read-delay-ms", 50, 0, Integer.MAX_VALUE);
        String commit = values.getOrDefault("commit", "unknown");
        String image = values.getOrDefault("image", "unknown");
        Path output = Path.of(values.getOrDefault("output", "tmp/results/" + runId));

        validateTopology(database, nodes, leader, r, w);

        return new LoadConfig(runId, database, nodes, leader, r, w, writePercent, requests, threads,
                hotKeys, seed, timeout, warmup, writeDelayMs, readDelayMs, commit, image, output);
    }

    private static void validateTopology(Database database, List<URI> nodes, URI leader, int r, int w) {
        if (database == Database.LEADER_FOLLOWER) {
            if (nodes.size() != N) {
                throw new UsageException("leader-follower needs all " + N + " node origins in --nodes, got " + nodes.size());
            }
            if (leader == null) {
                throw new UsageException("leader-follower needs --leader");
            }
            if (!nodes.contains(leader)) {
                throw new UsageException("--leader " + leader + " is not one of --nodes");
            }
        } else {
            if (leader != null) {
                throw new UsageException("--leader applies only to leader-follower");
            }
            if (nodes.size() != 1 && nodes.size() != N) {
                throw new UsageException("leaderless needs the ALB alone or all " + N + " node origins in --nodes, got "
                        + nodes.size());
            }
            if (r != 1 || w != N) {
                throw new UsageException("leaderless is fixed at R=1 and W=N=" + N + ", got R=" + r + " W=" + w);
            }
        }
    }

    // Accepts "--name value" and "--name=value"; rejects unknown, repeated and value-less flags
    private static Map<String, String> toMap(String[] args) {
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                throw new UsageException("unexpected argument '" + arg + "'");
            }
            String name;
            String value;
            int eq = arg.indexOf('=');
            if (eq >= 0) {
                name = arg.substring(2, eq);
                value = arg.substring(eq + 1);
            } else {
                name = arg.substring(2);
                if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                    throw new UsageException("--" + name + " needs a value");
                }
                value = args[++i];
            }
            if (!FLAGS.contains(name)) {
                throw new UsageException("unknown option --" + name);
            }
            if (values.put(name, value) != null) {
                throw new UsageException("--" + name + " is given more than once");
            }
        }
        return values;
    }

    private static String required(Map<String, String> values, String name) {
        String value = values.get(name);
        if (value == null || value.isBlank()) {
            throw new UsageException("--" + name + " is required");
        }
        return value;
    }

    private static int intValue(Map<String, String> values, String name, Integer defaultValue, int min, int max) {
        String raw = values.get(name);
        if (raw == null) {
            if (defaultValue == null) {
                throw new UsageException("--" + name + " is required");
            }
            return defaultValue;
        }
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new UsageException("--" + name + " must be an integer, got '" + raw + "'");
        }
        if (value < min || value > max) {
            throw new UsageException("--" + name + " must be between " + min + " and " + max + ", got " + value);
        }
        return value;
    }

    private static long longValue(Map<String, String> values, String name, long defaultValue) {
        String raw = values.get(name);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new UsageException("--" + name + " must be an integer, got '" + raw + "'");
        }
    }

    private static boolean booleanValue(Map<String, String> values, String name, boolean defaultValue) {
        String raw = values.get(name);
        if (raw == null) {
            return defaultValue;
        }
        return switch (raw) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new UsageException("--" + name + " must be true or false, got '" + raw + "'");
        };
    }

    private static List<URI> parseOrigins(String raw) {
        List<URI> origins = new ArrayList<>();
        Set<URI> seen = new HashSet<>();
        for (String part : raw.split(",", -1)) {
            URI origin = parseOrigin(part.trim(), "--nodes");
            if (!seen.add(origin)) {
                throw new UsageException("--nodes lists " + origin + " more than once");
            }
            origins.add(origin);
        }
        return origins;
    }

    // An origin is scheme://host[:port] with nothing after it but an optional trailing '/'
    private static URI parseOrigin(String raw, String flag) {
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw new UsageException(flag + " has an invalid URL '" + raw + "'");
        }
        boolean httpScheme = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
        String path = uri.getRawPath();
        boolean bare = (path == null || path.isEmpty() || path.equals("/"))
                && uri.getRawQuery() == null && uri.getRawFragment() == null && uri.getRawUserInfo() == null;
        if (!httpScheme || uri.getHost() == null || !bare) {
            throw new UsageException(flag + " needs origins like http://host:port, got '" + raw + "'");
        }
        return URI.create(uri.getScheme() + "://" + uri.getRawAuthority());
    }
}
