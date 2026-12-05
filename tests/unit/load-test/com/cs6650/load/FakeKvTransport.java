package com.cs6650.load;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * An in-memory, consistent KV store behind the KvTransport interface, for runner tests.
 * Versions start at 1 per key. The replying node_id is "n" + the origin's last port digit
 * (8081 and 8091 are n1). An override can replace any call's outcome, e.g. with a 503 or a timeout.
 */
final class FakeKvTransport implements KvTransport {

    /** One call, numbered in the order calls arrived (0-based, warmup included). */
    record Call(int index, String method, URI origin, String key, String value) {}

    private final Map<String, VersionedValue> store = new HashMap<>();
    private final AtomicInteger nextIndex = new AtomicInteger();
    final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    private volatile Function<Call, HttpOutcome> override = call -> null;

    /** Returns non-null from f to replace a call's outcome; the store is then left unchanged. */
    void override(Function<Call, HttpOutcome> f) {
        this.override = f;
    }

    @Override
    public HttpOutcome put(URI origin, String key, String value) {
        Call call = record("PUT", origin, key, value);
        HttpOutcome replaced = override.apply(call);
        if (replaced != null) {
            return replaced;
        }
        VersionedValue stored;
        synchronized (store) {
            VersionedValue previous = store.get(key);
            stored = new VersionedValue(key, value, previous == null ? 1 : previous.version() + 1, "n1",
                    "op-" + call.index());
            store.put(key, stored);
        }
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("key", key);
        reply.put("version", stored.version());
        reply.put("writer_id", stored.writer_id());
        reply.put("operation_id", stored.operation_id());
        reply.put("node_id", nodeId(origin));
        return HttpOutcome.response(201, json(reply));
    }

    @Override
    public HttpOutcome get(URI origin, String key) {
        Call call = record("GET", origin, key, null);
        HttpOutcome replaced = override.apply(call);
        if (replaced != null) {
            return replaced;
        }
        VersionedValue current;
        synchronized (store) {
            current = store.get(key);
        }
        if (current == null) {
            return HttpOutcome.response(404, "{\"error\":\"NOT_FOUND\",\"message\":\"Key not found\"}");
        }
        return HttpOutcome.response(200, valueReply(current, nodeId(origin)));
    }

    static String valueReply(VersionedValue v, String nodeId) {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("key", v.key());
        reply.put("value", v.value());
        reply.put("version", v.version());
        reply.put("writer_id", v.writer_id());
        reply.put("operation_id", v.operation_id());
        reply.put("node_id", nodeId);
        return json(reply);
    }

    static String nodeId(URI origin) {
        return "n" + (origin.getPort() % 10);
    }

    private Call record(String method, URI origin, String key, String value) {
        Call call = new Call(nextIndex.getAndIncrement(), method, origin, key, value);
        calls.add(call);
        return call;
    }

    private static String json(Map<String, Object> body) {
        try {
            return ProtocolJson.mapper().writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
