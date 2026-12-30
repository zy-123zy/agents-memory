package com.example.agentmemory;

import com.example.agentmemory.service.MilvusMemoryVectors;
import org.apache.ibatis.mapping.VendorDatabaseIdProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.CacheControl;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.WebContentInterceptor;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(MilvusMemoryVectors.Settings.class)
public class AgentMemoryApplication implements WebMvcConfigurer {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        var privateData = new WebContentInterceptor();
        privateData.setCacheControl(CacheControl.noStore());
        registry.addInterceptor(privateData).addPathPatterns("/sessions/**", "/memories/**", "/teams/**");
    }

    @Bean
    VendorDatabaseIdProvider databaseIdProvider() {
        return new VendorDatabaseIdProvider();
    }

    public static void main(String[] args) {
        SpringApplication.run(AgentMemoryApplication.class, args);
    }
}
