package com.cs6650.kv;
import java.util.Optional;
/** Implemented separately by both databases; empty read maps to HTTP 404. */
public interface KeyValueService {
    VersionedValue write(WriteRequest request);
    Optional<VersionedValue> read(String key);
    Optional<VersionedValue> localRead(String key);
    /** Remote replication must never recurse into public write coordination. */
    void applyReplica(VersionedValue value);
}
