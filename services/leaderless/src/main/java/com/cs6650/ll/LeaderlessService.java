package com.cs6650.ll;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.VersionedValue;
import com.cs6650.kv.WriteRequest;

/**
 * The Leaderless algorithm (W=5, R=1). Every node runs this same class; whichever node
 * receives a public write is the Write Coordinator for it.
 *
 * <p>Rules come from docs/agreements.md "Leaderless algorithm agreement". The unit tests in
 * tests/unit/leaderless/ are the executable version of those rules: make them pass one step
 * at a time (see tmp/LEADERLESS_GUIDE.md).
 */
public class LeaderlessService implements LeaderlessServiceContract {
    private static final Logger LOG = LoggerFactory.getLogger(LeaderlessService.class);

    private final LlConfiguration config;
    private final LocalStore store;
    private final PeerTransport peers;
    private final DelaySupport delays;
    private final Supplier<String> operationIds;

    public LeaderlessService(LlConfiguration config, LocalStore store, PeerTransport peers,
                             DelaySupport delays, Supplier<String> operationIds) {
        this.config = config;
        this.store = store;
        this.peers = peers;
        this.delays = delays;
        this.operationIds = operationIds;
    }

    public String nodeId() {
        return config.nodeId();
    }

    /* Public GET /kv. With R=1 a read is answered from this node only. */
    @Override
    public Optional<VersionedValue> read(String key) {
        pauseForRead();
        return store.get(key);
    }

    /**
     * GET /local_read. For Leaderless (R=1) this is exactly the same as {@link #read}.
     */
    @Override
    public Optional<VersionedValue> localRead(String key) {
        return read(key);
    }

    /**
     * PUT /internal/replicate, called by another node's coordinator.
     */
    @Override
    public void applyReplica(VersionedValue value) {
        pauseForWrite();
        store.applyIfNewer(value);
    }

    /**
     * Public PUT /kv. This node is the Write Coordinator.
     *   Do not hold any lock while calling peers: two coordinators writing at the same
     *   time would wait on each other forever (deadlock).
     */
    @Override
    public VersionedValue write(WriteRequest request) {
        long version = store.reserveNextVersion(request.key());
        VersionedValue tuple = new VersionedValue(
                request.key(), request.value(), version, config.nodeId(), operationIds.get()
        );
        for (String peerUrl : config.peerUrls()) {
            try {
                peers.replicate(peerUrl, tuple);
            } catch (IOException e) {
                LOG.error("Replication of key {} v {} to {} failed", tuple.key(), tuple.version(), peerUrl, e);
                throw new LlExceptions.DependencyException("peer " + peerUrl + " unavailable", e);
            }
        }
        pauseForWrite();
        store.applyIfNewer(tuple);
        return tuple;
    }

    /** wait for the read delay (50ms), convert the checked exception to unchecked exception. */
    private void pauseForRead() {
        try {
            delays.awaitReadDelay();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during read delay", e);
        }
    }

    /** wait for the write delay (200ms), convert the checked exception to unchecked exception. */
    private void pauseForWrite() {
        try {
            delays.awaitWriteDelay();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during write delay", e);
        }
    }
}
