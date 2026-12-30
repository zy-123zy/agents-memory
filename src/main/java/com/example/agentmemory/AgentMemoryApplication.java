package com.example.agentmemory;

import org.apache.ibatis.mapping.VendorDatabaseIdProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AgentMemoryApplication {
    @Bean
    VendorDatabaseIdProvider databaseIdProvider() {
        return new VendorDatabaseIdProvider();
    }

    public static void main(String[] args) {
        SpringApplication.run(AgentMemoryApplication.class, args);
    }
}
