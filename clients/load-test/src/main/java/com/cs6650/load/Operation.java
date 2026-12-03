package com.cs6650.load;

/**
 * One request the workload will send.
 *
 * @param requestId position in the timed run, 0-based (attempts.csv request_id); warmup writes use -1, -2, ...
 * @param value     the value to write; null for reads
 */
public record Operation(long requestId, String key, OpType type, String value) {
    public Operation {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("key must be nonempty");
        }
        if ((type == OpType.WRITE) != (value != null)) {
            throw new IllegalArgumentException("writes carry a value and reads do not");
        }
    }
}
