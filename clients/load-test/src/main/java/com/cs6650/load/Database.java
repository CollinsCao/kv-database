package com.cs6650.load;

/** The two databases under test, named as in experiments/matrix.csv. */
public enum Database {
    LEADER_FOLLOWER("leader-follower"),
    LEADERLESS("leaderless");

    private final String cliName;

    Database(String cliName) {
        this.cliName = cliName;
    }

    public String cliName() {
        return cliName;
    }

    public static Database fromCliName(String name) {
        for (Database d : values()) {
            if (d.cliName.equals(name)) {
                return d;
            }
        }
        throw new UsageException("--database must be leader-follower or leaderless, got '" + name + "'");
    }
}
