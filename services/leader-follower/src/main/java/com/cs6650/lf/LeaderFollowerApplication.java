package com.cs6650.lf;

import com.cs6650.kv.ProtocolJson;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(LfConfiguration.class)
public class LeaderFollowerApplication {
    public static void main(String[] args) {
        SpringApplication.run(LeaderFollowerApplication.class, args);
    }

    @Bean
    public ObjectMapper objectMapper() {
        return ProtocolJson.mapper();
    }
}
