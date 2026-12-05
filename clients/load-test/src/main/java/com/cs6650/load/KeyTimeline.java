package com.cs6650.load;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Starts operations and measures the gap since the previous operation start on the same key,
 * across all workers (attempts.csv gap_ns and previous_op_same_key).
 *
 * The start timestamp is taken inside the compare-and-set loop. If another worker starts an
 * operation on the key in between, the CAS fails and the timestamp is taken again, so along each
 * key's chain of operations the start times never go backwards and no gap is negative. The same
 * timestamp is the operation's start for latency, so gap and latency share one clock reading.
 */
public final class KeyTimeline {

    private record LastStart(long startNs, OpType type) {}

    /**
     * An operation's start.
     *
     * @param previousType the previous operation on this key; null for the key's first operation
     * @param gapNs        nanoseconds since that operation started; null for the key's first operation
     */
    public record Start(long startNs, OpType previousType, Long gapNs) {}

    private final Clock clock;
    private final Map<String, AtomicReference<LastStart>> lastStarts;

    public KeyTimeline(List<String> keys, Clock clock) {
        this.clock = clock;
        // Built once and never changed, so a plain HashMap is safe to read from every worker
        Map<String, AtomicReference<LastStart>> map = new HashMap<>();
        for (String key : keys) {
            map.put(key, new AtomicReference<>());
        }
        this.lastStarts = Map.copyOf(map);
    }

    /** Takes the start timestamp for an operation on {@code key} and links it to the previous one. */
    public Start start(String key, OpType type) {
        AtomicReference<LastStart> last = lastStarts.get(key);
        if (last == null) {
            throw new IllegalArgumentException("unknown key " + key);
        }
        while (true) {
            LastStart previous = last.get();
            long now = clock.nanoTime();
            if (last.compareAndSet(previous, new LastStart(now, type))) {
                return previous == null
                        ? new Start(now, null, null)
                        : new Start(now, previous.type(), now - previous.startNs());
            }
        }
    }
}
