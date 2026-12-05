package com.cs6650.load;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Chooses the origin each operation is sent to. Safe to share between workers.
 * No sticky sessions: the choice depends only on a shared round-robin counter, never on the key.
 */
public interface Router {

    URI target(Operation operation);

    static Router forConfig(LoadConfig config) {
        return config.database() == Database.LEADER_FOLLOWER
                ? new LeaderFollower(config.leader(), config.nodes())
                : new Leaderless(config.nodes());
    }

    /** Writes go to the leader; reads round-robin over all nodes, the leader included. */
    final class LeaderFollower implements Router {
        private final URI leader;
        private final RoundRobin reads;

        public LeaderFollower(URI leader, List<URI> nodes) {
            if (!nodes.contains(leader)) {
                throw new IllegalArgumentException("leader " + leader + " is not one of the nodes");
            }
            this.leader = leader;
            this.reads = new RoundRobin(nodes);
        }

        @Override
        public URI target(Operation operation) {
            return operation.type() == OpType.WRITE ? leader : reads.next();
        }
    }

    /**
     * Every operation round-robins over the origins. On AWS that is the ALB alone, which does the
     * spreading; locally, where there is no ALB, it is the five nodes.
     */
    final class Leaderless implements Router {
        private final RoundRobin all;

        public Leaderless(List<URI> origins) {
            this.all = new RoundRobin(origins);
        }

        @Override
        public URI target(Operation operation) {
            return all.next();
        }
    }

    final class RoundRobin {
        private final List<URI> origins;
        private final AtomicLong next = new AtomicLong();

        RoundRobin(List<URI> origins) {
            if (origins.isEmpty()) {
                throw new IllegalArgumentException("need at least one origin");
            }
            this.origins = List.copyOf(origins);
        }

        URI next() {
            return origins.get((int) Math.floorMod(next.getAndIncrement(), (long) origins.size()));
        }
    }
}
