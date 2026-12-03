package com.cs6650.load;

import com.cs6650.kv.ProtocolJson;
import com.cs6650.kv.VersionedValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Parses response bodies strictly against contracts/openapi.yaml, with the shared ProtocolJson
 * mapper (unknown fields and type coercion are rejected). A body that does not match the
 * contract is a ProtocolException, recorded as a failure rather than trusted.
 */
public final class KvReplies {
    private KvReplies() {}

    private static final ObjectMapper JSON = ProtocolJson.mapper();

    /** The contract's WriteReply (201). */
    record WriteReply(String key, long version, String writer_id, String operation_id, String node_id) {}

    /** The contract's ValueReply (200). */
    record ValueReply(String key, String value, long version, String writer_id, String operation_id, String node_id) {}

    /** A parsed success: the tuple and the node that answered. */
    public record Reply(VersionedValue tuple, String nodeId) {}

    /** The body of a successful response does not match the contract. */
    public static final class ProtocolException extends Exception {
        public ProtocolException(String message) {
            super(message);
        }
    }

    /** Parses a 201 write reply. The tuple carries the value the client sent, which the reply omits. */
    public static Reply parseWrite(String body, String expectedKey, String sentValue) throws ProtocolException {
        WriteReply reply = read(body, WriteReply.class);
        checkKeyAndNode(reply.key(), reply.node_id(), expectedKey);
        return new Reply(tuple(expectedKey, sentValue, reply.version(), reply.writer_id(), reply.operation_id()),
                reply.node_id());
    }

    /** Parses a 200 value reply. */
    public static Reply parseValue(String body, String expectedKey) throws ProtocolException {
        ValueReply reply = read(body, ValueReply.class);
        checkKeyAndNode(reply.key(), reply.node_id(), expectedKey);
        return new Reply(tuple(expectedKey, reply.value(), reply.version(), reply.writer_id(), reply.operation_id()),
                reply.node_id());
    }

    /** The {@code error} code of an Error body such as {"error":"NOT_FOUND",...}, or null if there is none. */
    public static String errorCode(String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        try {
            JsonNode error = JSON.readTree(body).get("error");
            return error != null && error.isTextual() ? error.asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static <T> T read(String body, Class<T> type) throws ProtocolException {
        try {
            T value = JSON.readValue(body, type);
            if (value == null) {
                throw new ProtocolException("empty body, expected " + type.getSimpleName());
            }
            return value;
        } catch (ProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new ProtocolException("body is not a valid " + type.getSimpleName() + ": " + e.getMessage());
        }
    }

    private static void checkKeyAndNode(String key, String nodeId, String expectedKey) throws ProtocolException {
        if (!expectedKey.equals(key)) {
            throw new ProtocolException("reply is for key " + key + ", expected " + expectedKey);
        }
        if (nodeId == null || nodeId.isEmpty()) {
            throw new ProtocolException("reply has no node_id");
        }
    }

    // VersionedValue's constructor enforces version >= 1 and non-empty writer_id and operation_id
    private static VersionedValue tuple(String key, String value, long version, String writerId, String operationId)
            throws ProtocolException {
        try {
            return new VersionedValue(key, value, version, writerId, operationId);
        } catch (IllegalArgumentException e) {
            throw new ProtocolException("invalid tuple: " + e.getMessage());
        }
    }
}
