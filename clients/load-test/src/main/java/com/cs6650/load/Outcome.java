package com.cs6650.load;

/** How a request ended. Every category is counted separately in summary.json; only OK is a success. */
public enum Outcome {
    /** 201 for a write or 200 for a read, with a body that matches the contract. */
    OK("ok"),
    /**
     * 404 with a contract Error body for a read: a valid answer that the key is absent,
     * judged stale if a reference existed.
     */
    NOT_FOUND("not_found"),
    /** 503: the node could not reach a replica it needed. */
    UNAVAILABLE("unavailable"),
    /** Any other status, e.g. 409 NOT_LEADER, 400, 500, an ALB's 502, or a 404 without an Error body. */
    OTHER_HTTP("other_http"),
    /** No complete response within --timeout-ms. */
    TIMEOUT("timeout"),
    /** Connection refused or reset, or another I/O error. */
    TRANSPORT("transport"),
    /** The expected status, but a body that does not match the contract. */
    PROTOCOL("protocol");

    private final String summaryName;

    Outcome(String summaryName) {
        this.summaryName = summaryName;
    }

    public String summaryName() {
        return summaryName;
    }
}
