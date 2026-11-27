package com.cs6650.kv;

import java.util.Optional;

/** Thread-safe per-node storage boundary shared by both replication strategies. */
public interface LocalStore {
    /** Pure local lookup; orchestration applies the configured read delay. */
    Optional<VersionedValue> get(String key);

    /** Atomic per-key maximum under VersionedValue.ORDER; false for older/duplicate values. */
    boolean applyIfNewer(VersionedValue value);

    /** Atomically reserve a positive version above this key's observed/reserved maximum. */
    long reserveNextVersion(String key);
}
