package com.cs6650.load;

/** A request's kind, written to attempts.csv as {@code read} or {@code write}. */
public enum OpType {
    READ("read"),
    WRITE("write");

    private final String csvName;

    OpType(String csvName) {
        this.csvName = csvName;
    }

    public String csvName() {
        return csvName;
    }
}
