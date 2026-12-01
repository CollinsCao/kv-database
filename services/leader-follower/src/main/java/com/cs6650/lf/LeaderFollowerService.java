package com.cs6650.lf;

import java.util.Optional;
import java.util.concurrent.ExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

/** LF domain orchestration: local storage, writes, reads, and ordered replication. */
@Service
@ConditionalOnBean(LocalStore.class)
public class LeaderFollowerService implements LeaderFollowerServiceContract {
    private static final Logger LOG = LoggerFactory.getLogger(LeaderFollowerService.class);

    private final LocalStore store;
    private final PeerTransport peers;
    private final LfConfiguration configuration;
    private final DelaySupport delays;
    private final OperationIdGenerator operationIds;
    private final OrderedReplicationCoordinator replication;
    private static final int WRITE_LOCK_STRIPE_COUNT = 64;
    private final Object[] writeLocks = new Object[WRITE_LOCK_STRIPE_COUNT];

    public LeaderFollowerService(LocalStore store, PeerTransport peers, LfConfiguration configuration,
                                 DelaySupport delays, OperationIdGenerator operationIds,
                                 OrderedReplicationCoordinator replication) {
        this.store = store;
        this.peers = peers;
        this.configuration = configuration;
        this.delays = delays;
        this.operationIds = operationIds;
        this.replication = replication;
        for (int i = 0; i < writeLocks.length; i++) {
            writeLocks[i] = new Object();
        }
    }

    @Override
    public VersionedValue write(WriteRequest request) {
        if (!"leader".equals(configuration.getRole())) {
            throw new LfExceptions.NotLeaderException();
        }

        Object writeLock = writeLocks[(request.key().hashCode() & 0x7fffffff) % WRITE_LOCK_STRIPE_COUNT];
        OrderedReplicationCoordinator.Submission submission;
        synchronized (writeLock) {
            long version;
            try {
                version = store.reserveNextVersion(request.key());
            } catch (RuntimeException e) {
                throw new LfExceptions.DependencyException("Unable to reserve write version", e);
            }
            String operationId = operationIds.newOperationId();
            VersionedValue value = new VersionedValue(request.key(), request.value(), version,
                configuration.getNodeId(), operationId);
            submission = replication.submit(request.key(), ack -> executeWrite(value, ack));
        }

        try {
            return submission.acknowledgment().get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LfExceptions.DependencyException("Write interrupted while awaiting quorum");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof LfExceptions.DependencyException dependency) throw dependency;
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new LfExceptions.DependencyException("Write quorum failed", cause);
        }
    }

    private void executeWrite(VersionedValue value,
                              java.util.concurrent.CompletableFuture<VersionedValue> ack) {
        try {
            int w = configuration.getWriteQuorumSize();
            if (w == 1) {
                applyLeader(value);
                ack.complete(value);
                propagateRemaining(value, 0, true);
            } else if (w == 3) {
                boolean first = replicateOne(value, configuration.getFollowerUrls().get(0));
                boolean second = replicateOne(value, configuration.getFollowerUrls().get(1));
                applyLeader(value);
                if (first && second) {
                    ack.complete(value);
                } else {
                    ack.completeExceptionally(new LfExceptions.DependencyException("W=3 required follower prefix failed"));
                }
                propagateRemaining(value, 2, false);
            } else {
                boolean all = true;
                for (String follower : configuration.getFollowerUrls()) {
                    all = replicateOne(value, follower) && all;
                }
                applyLeader(value);
                if (all) {
                    ack.complete(value);
                } else {
                    ack.completeExceptionally(new LfExceptions.DependencyException("W=5 follower quorum failed"));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!ack.isDone()) ack.completeExceptionally(new LfExceptions.DependencyException("Write delay interrupted", e));
            propagateAfterTerminalFailure(value);
        } catch (RuntimeException e) {
            if (!ack.isDone()) ack.completeExceptionally(e);
            propagateAfterTerminalFailure(value);
        }
    }

    private void applyLeader(VersionedValue value) throws InterruptedException {
        delays.awaitWriteDelay();
        boolean applied = store.applyIfNewer(value);
        if (!applied && value.version() > 0) {
            Optional<VersionedValue> current = store.get(value.key());
            if (current.isPresent() && VersionedValue.ORDER.compare(current.get(), value) > 0) {
                throw new LfExceptions.DependencyException("Leader could not apply reserved value without regression");
            }
        }
    }

    private boolean replicateOne(VersionedValue value, String follower) {
        try {
            peers.replicate(follower, value);
            return true;
        } catch (Exception e) {
            logReplicationFailure(value, follower, e);
            return false;
        }
    }

    private void propagateRemaining(VersionedValue value, int startIndex, boolean allFollowers) {
        int start = allFollowers ? 0 : startIndex;
        for (int i = start; i < configuration.getFollowerUrls().size(); i++) {
            replicateOne(value, configuration.getFollowerUrls().get(i));
        }
    }

    private void logReplicationFailure(VersionedValue value, String peer, Exception e) {
        LOG.error("Replication failure key={}, version={}, operationId={}, peer={}",
            value.key(), value.version(), value.operation_id(), peer, e);
    }

    @Override
    public Optional<VersionedValue> read(String key) {
        if (configuration.getReadQuorumSize() == 1) {
            return localRead(key);
        }

        if (!"leader".equals(configuration.getRole())) {
            try {
                delays.awaitReadDelay();
                return peers.publicRead(configuration.getLeaderUrl(), key);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LfExceptions.DependencyException("Follower forwarding read interrupted", e);
            } catch (Exception e) {
                throw new LfExceptions.DependencyException("Follower forwarding read failed", e);
            }
        }

        try {
            delays.awaitReadDelay();
            if (configuration.getReadQuorumSize() == 3) {
                Optional<VersionedValue> maximum = Optional.empty();
                for (int i = 0; i < 3; i++) {
                    Optional<VersionedValue> response = peers.localRead(configuration.getFollowerUrls().get(i), key);
                    maximum = maximumOf(maximum, response);
                }
                return maximum;
            }

            Optional<VersionedValue> maximum = store.get(key);
            for (String follower : configuration.getFollowerUrls()) {
                maximum = maximumOf(maximum, peers.localRead(follower, key));
            }
            return maximum;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LfExceptions.DependencyException("Leader read interrupted", e);
        } catch (LfExceptions.DependencyException e) {
            throw e;
        } catch (Exception e) {
            throw new LfExceptions.DependencyException("Required read quorum failed", e);
        }
    }

    @Override
    public Optional<VersionedValue> localRead(String key) {
        if (key == null || key.isEmpty()) {
            throw new LfExceptions.InvalidRequestException("key must be nonempty");
        }
        try {
            delays.awaitReadDelay();
            return store.get(key);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LfExceptions.DependencyException("Local read interrupted", e);
        }
    }

    @Override
    public void applyReplica(VersionedValue value) {
        try {
            delays.awaitWriteDelay();
            store.applyIfNewer(value);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LfExceptions.DependencyException("Replica write interrupted", e);
        } catch (RuntimeException e) {
            throw new LfExceptions.DependencyException("Replica storage failed", e);
        }
    }

    private void propagateAfterTerminalFailure(VersionedValue value) {
        int w = configuration.getWriteQuorumSize();
        if (w == 1) propagateRemaining(value, 0, true);
        if (w == 3) propagateRemaining(value, 2, false);
    }

    private static Optional<VersionedValue> maximumOf(Optional<VersionedValue> left,
                                                       Optional<VersionedValue> right) {
        if (left.isEmpty()) return right;
        if (right.isEmpty()) return left;
        return VersionedValue.ORDER.compare(left.get(), right.get()) >= 0 ? left : right;
    }
}
