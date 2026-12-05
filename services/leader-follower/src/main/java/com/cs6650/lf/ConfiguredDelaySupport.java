package com.cs6650.lf;

import org.springframework.stereotype.Component;

/** Production sleeper for orchestrated storage actions. */
@Component
public class ConfiguredDelaySupport implements DelaySupport {
    private final LfConfiguration configuration;

    public ConfiguredDelaySupport(LfConfiguration configuration) {
        this.configuration = configuration;
    }

    @Override
    public void awaitWriteDelay() throws InterruptedException {
        Thread.sleep(configuration.getWriteDelayMs());
    }

    @Override
    public void awaitReadDelay() throws InterruptedException {
        Thread.sleep(configuration.getReadDelayMs());
    }
}
