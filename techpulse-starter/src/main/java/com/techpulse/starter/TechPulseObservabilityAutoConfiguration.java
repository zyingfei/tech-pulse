package com.techpulse.starter;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

/**
 * Shared auto-configuration for observability across all TechPulse services.
 *
 * <p>Provides:
 * <ul>
 *   <li>Prometheus metrics export (via micrometer-registry-prometheus, pulled transitively)</li>
 *   <li>OpenTelemetry trace context propagation (via javaagent, configured at runtime)</li>
 *   <li>Custom metric binders for TechPulse-specific counters</li>
 * </ul>
 *
 * <p>Structured JSON logging is configured via logback-spring.xml in each service,
 * with shared patterns provided by the starter's resources.
 */
@AutoConfiguration
@ConditionalOnClass(MeterRegistry.class)
public class TechPulseObservabilityAutoConfiguration {

    @Bean
    public TechPulseMetrics techPulseMetrics(MeterRegistry meterRegistry) {
        return new TechPulseMetrics(meterRegistry);
    }
}
