package com.techpulse.starter.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Counter factory for security-relevant events.
 *
 * <p>All counters use low-cardinality tags only — never a JWT body, cookie value, or raw error
 * message. Reason tags are drawn from fixed allowlists so Prometheus cardinality stays bounded.
 *
 * <p>Counters:
 *
 * <ul>
 *   <li>{@code techpulse.security.access.auth} — tags: {@code result}, {@code reason}
 *   <li>{@code techpulse.security.internal.auth} — tags: {@code result}, {@code reason}, {@code
 *       caller}, {@code callee}
 *   <li>{@code techpulse.security.authorization.denial} — tags: {@code caller}, {@code callee},
 *       {@code rpc}
 * </ul>
 */
public class SecurityMetrics {

    public static final String REASON_SUCCESS = "success";
    public static final String REASON_MISSING = "missing";
    public static final String REASON_INVALID_SIG = "invalid_sig";
    public static final String REASON_EXPIRED = "expired";
    public static final String REASON_AUD_MISMATCH = "aud_mismatch";
    public static final String REASON_ISS_MISMATCH = "iss_mismatch";
    public static final String REASON_OTHER = "other";

    private final MeterRegistry registry;

    public SecurityMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public Counter accessAuth(String result, String reason) {
        return Counter.builder("techpulse.security.access.auth")
                .tag("result", result)
                .tag("reason", reason)
                .register(registry);
    }

    public Counter internalAuth(String result, String reason, String caller, String callee) {
        return Counter.builder("techpulse.security.internal.auth")
                .tag("result", result)
                .tag("reason", reason)
                .tag("caller", caller == null || caller.isBlank() ? "unknown" : caller)
                .tag("callee", callee == null || callee.isBlank() ? "unknown" : callee)
                .register(registry);
    }

    public Counter authorizationDenial(String caller, String callee, String rpc) {
        return Counter.builder("techpulse.security.authorization.denial")
                .tag("caller", caller == null || caller.isBlank() ? "unknown" : caller)
                .tag("callee", callee == null || callee.isBlank() ? "unknown" : callee)
                .tag("rpc", rpc == null || rpc.isBlank() ? "unknown" : rpc)
                .register(registry);
    }
}
