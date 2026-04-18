package com.techpulse.starter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Centralized metrics helper for TechPulse services.
 *
 * <p>Provides pre-built counters and timers for common cross-cutting concerns
 * (gRPC calls, LLM usage, cache operations). Services inject this bean and
 * call the relevant methods instead of creating ad-hoc metrics.
 */
public class TechPulseMetrics {

    private final MeterRegistry registry;

    public TechPulseMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Count a gRPC call by service and method. */
    public Counter grpcCallCounter(String service, String method) {
        return Counter.builder("techpulse.grpc.calls")
                .tag("service", service)
                .tag("method", method)
                .register(registry);
    }

    /** Time a gRPC call by service and method. */
    public Timer grpcCallTimer(String service, String method) {
        return Timer.builder("techpulse.grpc.latency")
                .tag("service", service)
                .tag("method", method)
                .register(registry);
    }

    /** Count LLM requests by model and status. */
    public Counter llmRequestCounter(String model, String status) {
        return Counter.builder("techpulse.llm.requests")
                .tag("model", model)
                .tag("status", status)
                .register(registry);
    }

    /** Count LLM tokens by model and direction (input/output). */
    public Counter llmTokenCounter(String model, String direction) {
        return Counter.builder("techpulse.llm.tokens")
                .tag("model", model)
                .tag("direction", direction)
                .register(registry);
    }

    /** Time LLM inference calls. */
    public Timer llmLatencyTimer(String model) {
        return Timer.builder("techpulse.llm.latency")
                .tag("model", model)
                .register(registry);
    }

    /** Count throttled LLM requests. */
    public Counter llmThrottledCounter(String model) {
        return Counter.builder("techpulse.llm.throttled")
                .tag("model", model)
                .register(registry);
    }

    /** Access the raw registry for service-specific metrics. */
    public MeterRegistry getRegistry() {
        return registry;
    }
}
