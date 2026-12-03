package com.cs6650.load;

/**
 * A response sorted into an Outcome, with the parsed reply when there is one.
 *
 * @param reply the parsed tuple and node for OK; null otherwise
 * @param error attempts.csv error column: empty for OK, otherwise what went wrong,
 *              e.g. {@code http_503:DEPENDENCY_FAILURE} or {@code timeout: TimeoutException}
 */
public record Classified(Outcome outcome, KvReplies.Reply reply, String error) {

    /**
     * @param sentValue the value a write sent, which the write reply omits; null for reads
     */
    public static Classified of(OpType type, String key, String sentValue, HttpOutcome http) {
        switch (http.failure()) {
            case TIMEOUT:
                return new Classified(Outcome.TIMEOUT, null, "timeout: " + http.detail());
            case TRANSPORT:
                return new Classified(Outcome.TRANSPORT, null, "transport: " + http.detail());
            case NONE:
                break;
        }
        int status = http.status();
        int expected = type == OpType.WRITE ? 201 : 200;
        if (status == expected) {
            try {
                KvReplies.Reply reply = type == OpType.WRITE
                        ? KvReplies.parseWrite(http.body(), key, sentValue)
                        : KvReplies.parseValue(http.body(), key);
                return new Classified(Outcome.OK, reply, "");
            } catch (KvReplies.ProtocolException e) {
                return new Classified(Outcome.PROTOCOL, null, "protocol: " + e.getMessage());
            }
        }
        String code = KvReplies.errorCode(http.body());
        String error = "http_" + status + (code == null ? "" : ":" + code);
        if (status == 404 && type == OpType.READ) {
            return new Classified(Outcome.NOT_FOUND, null, error);
        }
        if (status == 503) {
            return new Classified(Outcome.UNAVAILABLE, null, error);
        }
        return new Classified(Outcome.OTHER_HTTP, null, error);
    }
}
