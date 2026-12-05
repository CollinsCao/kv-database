package com.cs6650.kv;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe, in-memory implementation of the storage boundary used by every node.
 *
 * <p>Each key has its own short critical section. Network calls and simulated storage
 * delays deliberately live outside this class so one slow peer cannot hold a store lock.</p>
 */
public final class InMemoryLocalStore implements LocalStore {
    private final ConcurrentMap<String, KeyState> states = new ConcurrentHashMap<>();

    @Override
    public Optional<VersionedValue> get(String key) {
        validateKey(key);
        KeyState state = states.get(key);
        return state == null ? Optional.empty() : Optional.ofNullable(state.current());
    }

    @Override
    public boolean applyIfNewer(VersionedValue candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("value is required");
        }
        return states.computeIfAbsent(candidate.key(), ignored -> new KeyState()).apply(candidate);
    }

    @Override
    public long reserveNextVersion(String key) {
        validateKey(key);
        return states.computeIfAbsent(key, ignored -> new KeyState()).reserveNextVersion();
    }

    private static void validateKey(String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("key must be nonempty");
        }
    }

    private static final class KeyState {
        private volatile VersionedValue current;
        private long observedOrReservedVersion;

        VersionedValue current() {
            return current;
        }

        synchronized boolean apply(VersionedValue candidate) {
            observedOrReservedVersion = Math.max(observedOrReservedVersion, candidate.version());
            if (current == null || VersionedValue.ORDER.compare(candidate, current) > 0) {
                current = candidate;
                return true;
            }
            return false;
        }

        synchronized long reserveNextVersion() {
            if (observedOrReservedVersion == Long.MAX_VALUE) {
                throw new ArithmeticException("version exhausted for key");
            }
            return ++observedOrReservedVersion;
        }
    }
}
