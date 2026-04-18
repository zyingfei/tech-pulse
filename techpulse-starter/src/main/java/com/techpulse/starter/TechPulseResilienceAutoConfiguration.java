package com.techpulse.starter;

import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;

/**
 * Shared auto-configuration for resilience concerns across all TechPulse services.
 *
 * <p>Provides:
 * <ul>
 *   <li>Caffeine-backed local cache manager with sensible defaults</li>
 *   <li>Resilience4j is auto-configured by its own starter (pulled transitively)</li>
 *   <li>Bucket4j beans can be configured per-service in application.yml</li>
 * </ul>
 */
@AutoConfiguration
@EnableCaching
@ConditionalOnClass(Caffeine.class)
public class TechPulseResilienceAutoConfiguration {

    @Bean
    public CacheManager cacheManager() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCaffeine(
                Caffeine.newBuilder()
                        .maximumSize(10_000)
                        .expireAfterWrite(5, TimeUnit.MINUTES)
                        .recordStats());
        return manager;
    }
}
