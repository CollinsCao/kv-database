package com.cs6650.load;

import com.cs6650.kv.VersionedValue;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StalenessOracleTest {

    private static final String KEY = "hot-1";

    private static VersionedValue tuple(long version, String writer, String operation) {
        return new VersionedValue(KEY, "v" + version, version, writer, operation);
    }

    private static VersionedValue tuple(long version) {
        return tuple(version, "n1", "op-" + version);
    }

    private static StalenessOracle oracleWithReference(VersionedValue reference) {
        StalenessOracle oracle = new StalenessOracle(List.of(KEY, "hot-2"));
        oracle.beginWrite(KEY);
        oracle.endWrite(KEY, reference);
        return oracle;
    }

    @Test
    void withoutAReferenceThereIsNoVerdict() {
        StalenessOracle oracle = new StalenessOracle(List.of(KEY));
        StalenessOracle.ReadSnapshot snapshot = oracle.beginRead(KEY);
        assertNull(snapshot.reference());
        assertEquals(Staleness.NO_REFERENCE, StalenessOracle.judge(snapshot, 200, tuple(1)));
        assertEquals(Staleness.NO_REFERENCE, StalenessOracle.judge(snapshot, 404, null));
    }

    @Test
    void olderVersionIsStaleAndEqualOrNewerIsFresh() {
        StalenessOracle.ReadSnapshot snapshot = oracleWithReference(tuple(3)).beginRead(KEY);
        assertEquals(Staleness.STALE, StalenessOracle.judge(snapshot, 200, tuple(2)));
        assertEquals(Staleness.FRESH, StalenessOracle.judge(snapshot, 200, tuple(3)));
        assertEquals(Staleness.FRESH, StalenessOracle.judge(snapshot, 200, tuple(4)),
                "a newer tuple from a write still in flight is not stale");
    }

    @Test
    void equalVersionsAreOrderedByWriterThenOperation() {
        StalenessOracle.ReadSnapshot snapshot = oracleWithReference(tuple(5, "n2", "op-b")).beginRead(KEY);
        assertEquals(Staleness.STALE, StalenessOracle.judge(snapshot, 200, tuple(5, "n1", "op-z")));
        assertEquals(Staleness.STALE, StalenessOracle.judge(snapshot, 200, tuple(5, "n2", "op-a")));
        assertEquals(Staleness.FRESH, StalenessOracle.judge(snapshot, 200, tuple(5, "n3", "op-a")));
    }

    @Test
    void notFoundIsStaleOnlyWhenAReferenceExisted() {
        StalenessOracle oracle = oracleWithReference(tuple(1));
        assertEquals(Staleness.STALE, StalenessOracle.judge(oracle.beginRead(KEY), 404, null));
        assertEquals(Staleness.NO_REFERENCE, StalenessOracle.judge(oracle.beginRead("hot-2"), 404, null));
    }

    @Test
    void failedReadsAreNotJudged() {
        StalenessOracle.ReadSnapshot snapshot = oracleWithReference(tuple(1)).beginRead(KEY);
        for (int status : new int[]{0, 400, 409, 500, 503}) {
            assertEquals(Staleness.NOT_JUDGED, StalenessOracle.judge(snapshot, status, null), "status " + status);
        }
    }

    @Test
    void okWithoutATupleIsAProgrammingError() {
        StalenessOracle.ReadSnapshot snapshot = oracleWithReference(tuple(1)).beginRead(KEY);
        assertThrows(IllegalArgumentException.class, () -> StalenessOracle.judge(snapshot, 200, null));
    }

    @Test
    void outOfOrderAcknowledgementsKeepTheMaximum() {
        StalenessOracle oracle = new StalenessOracle(List.of(KEY));
        oracle.beginWrite(KEY);
        oracle.beginWrite(KEY);
        oracle.endWrite(KEY, tuple(4)); // the later write is acknowledged first
        oracle.endWrite(KEY, tuple(3));
        assertEquals(tuple(4), oracle.beginRead(KEY).reference());
    }

    @Test
    void failedWriteLeavesTheReferenceAndEndsTheInflightWrite() {
        StalenessOracle oracle = oracleWithReference(tuple(2));
        oracle.beginWrite(KEY);
        assertTrue(oracle.beginRead(KEY).inflightWrite());
        oracle.endWrite(KEY, null);
        assertEquals(tuple(2), oracle.beginRead(KEY).reference());
        assertFalse(oracle.beginRead(KEY).inflightWrite());
    }

    @Test
    void inflightWriteIsRecordedSeparatelyFromStaleness() {
        StalenessOracle oracle = oracleWithReference(tuple(1));
        oracle.beginWrite(KEY);
        StalenessOracle.ReadSnapshot during = oracle.beginRead(KEY);
        assertTrue(during.inflightWrite());
        assertEquals(tuple(1), during.reference(), "an unacknowledged write is not a reference yet");
        assertEquals(Staleness.FRESH, StalenessOracle.judge(during, 200, tuple(1)));
    }

    @Test
    void laterAcknowledgementNeverRelabelsAnEarlierRead() {
        StalenessOracle oracle = oracleWithReference(tuple(1));
        oracle.beginWrite(KEY);
        StalenessOracle.ReadSnapshot readStart = oracle.beginRead(KEY);
        oracle.endWrite(KEY, tuple(2)); // acknowledged while the read is still running
        assertEquals(Staleness.FRESH, StalenessOracle.judge(readStart, 200, tuple(1)));
        assertEquals(Staleness.STALE, StalenessOracle.judge(oracle.beginRead(KEY), 200, tuple(1)),
                "a read that starts after the acknowledgement is judged against it");
    }

    @Test
    void keysAreIndependentAndUnknownKeysAreRejected() {
        StalenessOracle oracle = oracleWithReference(tuple(7));
        assertNull(oracle.beginRead("hot-2").reference());
        assertThrows(IllegalArgumentException.class, () -> oracle.beginRead("cold"));
        assertThrows(IllegalArgumentException.class, () -> oracle.beginWrite("cold"));
    }

    @Test
    void tupleForAnotherKeyIsRejectedButStillEndsTheWrite() {
        StalenessOracle oracle = new StalenessOracle(List.of(KEY, "hot-2"));
        oracle.beginWrite(KEY);
        VersionedValue other = new VersionedValue("hot-2", "v", 1, "n1", "op");
        assertThrows(IllegalArgumentException.class, () -> oracle.endWrite(KEY, other));
        assertNull(oracle.beginRead(KEY).reference());
        assertFalse(oracle.beginRead(KEY).inflightWrite());
    }

    @Test
    void concurrentAcknowledgementsKeepTheMaximum() throws Exception {
        StalenessOracle oracle = new StalenessOracle(List.of(KEY));
        int threads = 32;
        int perThread = 1_000;
        long[] highest = new long[threads];
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int t = 0; t < threads; t++) {
            int id = t;
            pool.submit(() -> {
                Random random = new Random(id);
                go.await();
                for (int i = 0; i < perThread; i++) {
                    long version = 1 + random.nextInt(1_000_000);
                    highest[id] = Math.max(highest[id], version);
                    oracle.beginWrite(KEY);
                    oracle.endWrite(KEY, tuple(version, "n" + id, "op-" + id + "-" + i));
                }
                return null;
            });
        }
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        long expected = 0;
        for (long h : highest) {
            expected = Math.max(expected, h);
        }
        assertEquals(expected, oracle.beginRead(KEY).reference().version());
        assertFalse(oracle.beginRead(KEY).inflightWrite());
    }
}
