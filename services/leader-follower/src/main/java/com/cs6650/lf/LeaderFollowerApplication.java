package com.cs6650.lf;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(LfConfiguration.class)
public class LeaderFollowerApplication { public static void main(String[] args) { SpringApplication.run(LeaderFollowerApplication.class, args); } }
