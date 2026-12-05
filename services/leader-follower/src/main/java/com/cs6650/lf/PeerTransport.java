package com.cs6650.lf;

import java.io.IOException;
import java.util.Optional;

import com.cs6650.kv.VersionedValue;

/** Bounded transport boundary for future LF orchestration; no HTTP implementation is added in Phase 1. */
public interface PeerTransport {
    void replicate(String origin, VersionedValue value) throws IOException;

    Optional<VersionedValue> localRead(String origin, String key) throws IOException;

    Optional<VersionedValue> publicRead(String origin, String key) throws IOException;
}
