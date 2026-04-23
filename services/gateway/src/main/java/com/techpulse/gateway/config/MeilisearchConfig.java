package com.techpulse.gateway.config;

import com.meilisearch.sdk.Client;
import com.meilisearch.sdk.Config;
import com.techpulse.gateway.browser.BrowserFacadeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class MeilisearchConfig {
    @Bean
    public Client meilisearchClient(BrowserFacadeProperties properties) {
        return new Client(new Config(properties.meiliUrl(), properties.meiliMasterKey()));
    }
}
