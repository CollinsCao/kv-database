package com.cs6650.load;

import com.cs6650.kv.VersionedValue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Decides whether reads are stale, per docs/agreements.md "Workload and measurement".
 *
 * For each key it keeps the highest acknowledged tuple (version, writer_id, operation_id), compared
 * with the shared VersionedValue.ORDER, and how many writes to the key are in flight.
 * A read snapshots both when it starts and is judged against that snapshot only, so a write
 * acknowledged after the read started never relabels it.
 *
 * Usage per write: beginWrite, send, then endWrite in a finally block.
 * Usage per read: beginRead, send, then judge.
 */
public final class StalenessOracle {

    private static final class KeyState {
        final AtomicReference<VersionedValue> acknowledged = new AtomicReference<>();
        final AtomicInteger inflightWrites = new AtomicInteger();
    }

    /**
     * What a read saw when it started.
     *
     * @param reference     highest acknowledged tuple, or null if no write to the key was acknowledged yet
     * @param inflightWrite whether a write to the key had been sent but not yet answered
     */
    public record ReadSnapshot(VersionedValue reference, boolean inflightWrite) {}

    private final Map<String, KeyState> keys;

    public StalenessOracle(List<String> keyNames) {
        Map<String, KeyState> map = new HashMap<>();
        for (String key : keyNames) {
            map.put(key, new KeyState());
        }
        this.keys = Map.copyOf(map);
    }

    public void beginWrite(String key) {
        state(key).inflightWrites.incrementAndGet();
    }

    /**
     * Ends a write. {@code acknowledged} is the tuple of a successful write, or null if it failed.
     * The reference is raised to the maximum, never assigned, because acknowledgements of
     * concurrent writes can arrive in any order. It is raised before the in-flight count drops,
     * so a read that starts after this returns sees the write.
     */
    public void endWrite(String key, VersionedValue acknowledged) {
        KeyState state = state(key);
        try {
            if (acknowledged != null) {
                if (!acknowledged.key().equals(key)) {
                    throw new IllegalArgumentException("acknowledged tuple is for " + acknowledged.key() + ", not " + key);
                }
                state.acknowledged.accumulateAndGet(acknowledged, StalenessOracle::max);
            }
        } finally {
            state.inflightWrites.decrementAndGet();
        }
    }

    public ReadSnapshot beginRead(String key) {
        KeyState state = state(key);
        boolean inflight = state.inflightWrites.get() > 0;
        return new ReadSnapshot(state.acknowledged.get(), inflight);
    }

    /** The current reference for a key, or null; for warmup checks and tests. */
    public VersionedValue reference(String key) {
        return state(key).acknowledged.get();
    }

    /**
     * Judges a read against what it saw at its start.
     *
     * @param httpStatus the read's status; anything but 200 or 404 is a failure and is not judged
     * @param returned   the tuple a 200 returned; ignored otherwise
     */
    public static Staleness judge(ReadSnapshot snapshot, int httpStatus, VersionedValue returned) {
        if (httpStatus == 200) {
            if (returned == null) {
                throw new IllegalArgumentException("a 200 read must return a tuple");
            }
            if (snapshot.reference() == null) {
                return Staleness.NO_REFERENCE;
            }
            return VersionedValue.ORDER.compare(returned, snapshot.reference()) < 0 ? Staleness.STALE : Staleness.FRESH;
        }
        if (httpStatus == 404) {
            return snapshot.reference() == null ? Staleness.NO_REFERENCE : Staleness.STALE;
        }
        return Staleness.NOT_JUDGED;
    }

    private static VersionedValue max(VersionedValue current, VersionedValue candidate) {
        return current == null || VersionedValue.ORDER.compare(candidate, current) > 0 ? candidate : current;
    }

    private KeyState state(String key) {
        KeyState state = keys.get(key);
        if (state == null) {
            throw new IllegalArgumentException("unknown key " + key);
        }
        return state;
    }
}
