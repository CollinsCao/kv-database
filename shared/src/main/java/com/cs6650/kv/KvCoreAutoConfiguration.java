package com.cs6650.kv;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/** Makes the shared store available to both Spring Boot database applications. */
@AutoConfiguration
public class KvCoreAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(LocalStore.class)
    public LocalStore localStore() {
        return new InMemoryLocalStore();
    }
}
