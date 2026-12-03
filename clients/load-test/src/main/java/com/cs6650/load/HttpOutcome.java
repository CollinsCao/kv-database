package com.cs6650.load;

/**
 * What one HTTP request produced, before the body is parsed.
 *
 * @param status  the HTTP status, or 0 if no complete response arrived
 * @param body    the response body; empty if there was none
 * @param failure why no complete response arrived; NONE if one did
 * @param detail  the exception message for a failure; null otherwise
 */
public record HttpOutcome(int status, String body, Failure failure, String detail) {

    public enum Failure {
        NONE,
        /** No complete response within the timeout, headers and body together. */
        TIMEOUT,
        /** Connection refused or reset, or another I/O error. */
        TRANSPORT
    }

    public static HttpOutcome response(int status, String body) {
        return new HttpOutcome(status, body == null ? "" : body, Failure.NONE, null);
    }

    public static HttpOutcome timeout(String detail) {
        return new HttpOutcome(0, "", Failure.TIMEOUT, detail);
    }

    public static HttpOutcome transport(String detail) {
        return new HttpOutcome(0, "", Failure.TRANSPORT, detail);
    }
}
