package com.cs6650.load;

import java.net.URI;

/** Sends the public KV requests. Implementations never retry and never throw for a failed request. */
public interface KvTransport {
    /** PUT /kv with {"key", "value"}. */
    HttpOutcome put(URI origin, String key, String value);

    /** GET /kv?key=... */
    HttpOutcome get(URI origin, String key);
}
