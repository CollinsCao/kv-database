package com.cs6650.ll;

/** Exceptions the controller maps to HTTP status codes. */
public final class LlExceptions {
    private LlExceptions() {}

    /** A peer could not be reached or failed: logged, then HTTP 503. */
    public static final class DependencyException extends RuntimeException {
        public DependencyException(String message, Throwable cause) { super(message, cause); }
    }
}
