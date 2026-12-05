package com.cs6650.lf;

/** Injectable storage-action delay boundary; storage implementations remain sleep-free. */
public interface DelaySupport {
    void awaitWriteDelay() throws InterruptedException;
    void awaitReadDelay() throws InterruptedException;
}
