package com.example.agentmemory;

import com.example.agentmemory.service.MilvusMemoryVectors;
import org.apache.ibatis.mapping.VendorDatabaseIdProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(MilvusMemoryVectors.Settings.class)
public class AgentMemoryApplication {
    @Bean
    VendorDatabaseIdProvider databaseIdProvider() {
        return new VendorDatabaseIdProvider();
    }

    public static void main(String[] args) {
        SpringApplication.run(AgentMemoryApplication.class, args);
    }
}
