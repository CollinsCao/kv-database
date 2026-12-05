package com.cs6650.ll;

import java.util.UUID;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import com.cs6650.kv.LocalStore;
import com.cs6650.kv.ProtocolJson;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Wires one Leaderless node. The {@link LocalStore} bean comes from the shared module
 * (Common KV core part); until that exists the app cannot start, but unit tests run.
 */
@SpringBootApplication
public class LeaderlessApplication {
    public static void main(String[] args) {
        SpringApplication.run(LeaderlessApplication.class, args);
    }

    @Bean
    public ObjectMapper objectMapper() {
        return ProtocolJson.mapper();
    }

    @Bean
    public LlConfiguration llConfiguration(Environment env) {
        return LlConfiguration.fromEnvironment(env);
    }

    @Bean
    public LeaderlessService leaderlessService(LocalStore store, LlConfiguration config) {
        return new LeaderlessService(config, store, new HttpPeerTransport(), DelaySupport.sleeping(config),
            () -> UUID.randomUUID().toString());
    }
}
