package com.cs6650.ll;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.VersionedValue;

/**
 * Test double that follows the LocalStore contract in shared/. The real engine belongs to
 * the Common KV core part; this lets Leaderless be tested before that is finished.
 */
final class FakeLocalStore implements LocalStore {
    private final ConcurrentHashMap<String, VersionedValue> values = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> clock = new ConcurrentHashMap<>();

    @Override
    public Optional<VersionedValue> get(String key) {
        return Optional.ofNullable(values.get(key));
    }

    @Override
    public boolean applyIfNewer(VersionedValue value) {
        clock.merge(value.key(), value.version(), Math::max);
        boolean[] applied = {false};
        values.compute(value.key(), (k, current) -> {
            if (current == null || VersionedValue.ORDER.compare(value, current) > 0) {
                applied[0] = true;
                return value;
            }
            return current;
        });
        return applied[0];
    }

    @Override
    public long reserveNextVersion(String key) {
        return clock.merge(key, 1L, (old, one) -> old + 1);
    }
}
