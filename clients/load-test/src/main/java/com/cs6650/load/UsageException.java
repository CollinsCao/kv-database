package com.cs6650.load;

/** A command-line argument is missing or invalid. LoadClient prints the message and the usage, then exits 2. */
public class UsageException extends IllegalArgumentException {
    public UsageException(String message) {
        super(message);
    }
}
