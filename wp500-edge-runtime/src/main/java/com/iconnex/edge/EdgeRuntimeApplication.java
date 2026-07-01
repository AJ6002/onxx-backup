package com.iconnex.edge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties
@EnableScheduling
public class EdgeRuntimeApplication {
    public static void main(String[] args) {
        SpringApplication.run(EdgeRuntimeApplication.class, args);
    }
}
