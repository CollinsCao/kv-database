package com.cs6650.load;

import com.cs6650.kv.VersionedValue;

/**
 * One request as measured: a row of attempts.csv.
 *
 * @param targetNode        the origin the client sent to (the ALB for Leaderless on AWS)
 * @param coordinatorNode   node_id from the reply; null if there was no parsed reply
 * @param startOffsetNs     start, in nanoseconds since the timed run began (monotonic)
 * @param endOffsetNs       end, on the same scale
 * @param httpStatus        0 if no complete response arrived
 * @param returned          the tuple an OK reply carried; null otherwise
 * @param referenceAtStart  highest acknowledged tuple for the key when the request started; null if none
 * @param stale             the verdict for a read; null for a write
 * @param previousOpSameKey null for the key's first operation in the timed run
 * @param gapNs             null for the key's first operation in the timed run
 */
public record AttemptRecord(
        String runId,
        long requestId,
        String key,
        OpType operation,
        String targetNode,
        String coordinatorNode,
        long startEpochMs,
        long startOffsetNs,
        long endOffsetNs,
        int httpStatus,
        VersionedValue returned,
        VersionedValue referenceAtStart,
        Staleness stale,
        OpType previousOpSameKey,
        Long gapNs,
        boolean inflightWriteAtStart,
        Outcome outcome,
        String error) {

    public long latencyNs() {
        return endOffsetNs - startOffsetNs;
    }
}
