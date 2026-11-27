package com.cs6650.kv;
public record WriteRequest(String key, String value) {
    public WriteRequest {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("key must be nonempty");
        if (value == null) throw new IllegalArgumentException("value must be a string; empty is allowed");
    }
}
