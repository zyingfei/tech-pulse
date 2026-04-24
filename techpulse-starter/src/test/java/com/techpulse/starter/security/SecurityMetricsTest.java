package com.techpulse.starter.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class SecurityMetricsTest {

    @Test
    void access_auth_counter_is_tagged_by_result_and_reason() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SecurityMetrics metrics = new SecurityMetrics(registry);

        metrics.accessAuth("success", SecurityMetrics.REASON_SUCCESS).increment();
        metrics.accessAuth("failure", SecurityMetrics.REASON_EXPIRED).increment();
        metrics.accessAuth("failure", SecurityMetrics.REASON_EXPIRED).increment();

        assertThat(
                        registry.counter(
                                        "techpulse.security.access.auth",
                                        "result",
                                        "success",
                                        "reason",
                                        "success")
                                .count())
                .isEqualTo(1.0d);
        assertThat(
                        registry.counter(
                                        "techpulse.security.access.auth",
                                        "result",
                                        "failure",
                                        "reason",
                                        "expired")
                                .count())
                .isEqualTo(2.0d);
    }

    @Test
    void internal_auth_counter_fills_unknown_for_blank_caller_callee() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SecurityMetrics metrics = new SecurityMetrics(registry);

        metrics.internalAuth("failure", SecurityMetrics.REASON_AUD_MISMATCH, null, "").increment();

        assertThat(
                        registry.counter(
                                        "techpulse.security.internal.auth",
                                        "result",
                                        "failure",
                                        "reason",
                                        "aud_mismatch",
                                        "caller",
                                        "unknown",
                                        "callee",
                                        "unknown")
                                .count())
                .isEqualTo(1.0d);
    }

    @Test
    void authorization_denial_counter_fills_unknown_for_blank_rpc() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SecurityMetrics metrics = new SecurityMetrics(registry);

        metrics.authorizationDenial("insight", "admin-service", null).increment();

        assertThat(
                        registry.counter(
                                        "techpulse.security.authorization.denial",
                                        "caller",
                                        "insight",
                                        "callee",
                                        "admin-service",
                                        "rpc",
                                        "unknown")
                                .count())
                .isEqualTo(1.0d);
    }
}
