package com.cs6650.load;

/** A read's staleness verdict, written to attempts.csv's stale column. */
public enum Staleness {
    /** Returned an older tuple than the acknowledged reference, or 404 although a reference existed. */
    STALE("true"),
    /** Returned the reference tuple or a newer one. */
    FRESH("false"),
    /** No write to the key had been acknowledged when the read started, so there is nothing to compare. */
    NO_REFERENCE(""),
    /** The read failed (503, timeout, transport or protocol error), so it returned no tuple to judge. */
    NOT_JUDGED("");

    private final String csvValue;

    Staleness(String csvValue) {
        this.csvValue = csvValue;
    }

    public String csvValue() {
        return csvValue;
    }
}
