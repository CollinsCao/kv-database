package com.cs6650.ll;

/**
 * Simulated storage time. Production sleeps 200 ms / 50 ms; tests inject a recorder.
 * The shared LocalStore never sleeps, so the service must call these exactly once
 * at the points the assignment specifies.
 */
public interface DelaySupport {
    void awaitWriteDelay() throws InterruptedException;

    void awaitReadDelay() throws InterruptedException;

    static DelaySupport sleeping(LlConfiguration config) {
        return new DelaySupport() {
            @Override public void awaitWriteDelay() throws InterruptedException { Thread.sleep(config.writeDelayMs()); }
            @Override public void awaitReadDelay() throws InterruptedException { Thread.sleep(config.readDelayMs()); }
        };
    }
}
