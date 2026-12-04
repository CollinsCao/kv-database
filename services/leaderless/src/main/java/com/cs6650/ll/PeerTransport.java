package com.cs6650.ll;

import java.io.IOException;

import com.cs6650.kv.VersionedValue;

/**
 * How a coordinator talks to one peer. Production uses HTTP ({@link HttpPeerTransport});
 * unit tests plug in an in-memory version so no network is needed.
 */
public interface PeerTransport {
    /** PUT {peer}/internal/replicate. Returns normally only when the peer answered 204. */
    void replicate(String peerUrl, VersionedValue value) throws IOException;
}
