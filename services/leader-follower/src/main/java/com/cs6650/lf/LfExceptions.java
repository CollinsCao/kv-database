package com.cs6650.lf;

public final class LfExceptions {
    private LfExceptions() {}

    public static final class NotLeaderException extends RuntimeException {
        public NotLeaderException() { super("Only the leader accepts public writes"); }
    }

    public static final class DependencyException extends RuntimeException {
        public DependencyException(String message) { super(message); }
        public DependencyException(String message, Throwable cause) { super(message, cause); }
    }

    public static final class InvalidRequestException extends RuntimeException {
        public InvalidRequestException(String message) { super(message); }
    }

    public static final class MissingKeyException extends RuntimeException {}
}
