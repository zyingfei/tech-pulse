package com.techpulse.starter.security;

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

/**
 * Translates Spring Security {@code oauth2-resource-server} authentication events into
 * {@link SecurityMetrics} counter bumps for the Cloudflare Access flow.
 *
 * <p>Reason tags are classified from the exception chain and validator error codes, not from raw
 * error messages — this keeps Prometheus cardinality bounded and avoids leaking token bytes.
 */
public class CloudflareAccessEventListener {

    private final SecurityMetrics metrics;

    public CloudflareAccessEventListener(SecurityMetrics metrics) {
        this.metrics = metrics;
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        // Only count Cloudflare Access successes (the same event type also fires for the
        // internal-JWT path, which has its own counter set). Distinguish by the principal type.
        if (event.getAuthentication() != null
                && event.getAuthentication().getDetails() instanceof TechPulsePrincipal) {
            metrics.accessAuth("success", SecurityMetrics.REASON_SUCCESS).increment();
        }
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        metrics.accessAuth("failure", classify(event.getException())).increment();
    }

    private String classify(Throwable e) {
        if (e == null) {
            return SecurityMetrics.REASON_OTHER;
        }
        Throwable cause = root(e);
        if (cause instanceof JwtValidationException jve) {
            // Validator codes come from JwtIssuerValidator / JwtTimestampValidator / our audience
            // validator. Map the first error description to a stable tag.
            String description =
                    jve.getErrors().stream()
                            .findFirst()
                            .map(err -> err.getDescription() == null ? "" : err.getDescription())
                            .orElse("")
                            .toLowerCase();
            // Check audience before issuer: the string "missing" contains "iss"
            // and would match the issuer rule otherwise.
            if (description.contains("audience") || description.contains("aud ")
                    || description.contains(" aud")) {
                return SecurityMetrics.REASON_AUD_MISMATCH;
            }
            if (description.contains("expired") || description.contains(" exp")
                    || description.contains("exp ")) {
                return SecurityMetrics.REASON_EXPIRED;
            }
            if (description.contains("issuer") || description.contains("iss ")
                    || description.contains(" iss")) {
                return SecurityMetrics.REASON_ISS_MISMATCH;
            }
            return SecurityMetrics.REASON_OTHER;
        }
        if (cause instanceof InvalidBearerTokenException) {
            String msg = cause.getMessage();
            if (msg != null && msg.toLowerCase().contains("sig")) {
                return SecurityMetrics.REASON_INVALID_SIG;
            }
            return SecurityMetrics.REASON_OTHER;
        }
        String name = cause.getClass().getSimpleName().toLowerCase();
        if (name.contains("signature")) {
            return SecurityMetrics.REASON_INVALID_SIG;
        }
        return SecurityMetrics.REASON_OTHER;
    }

    private static Throwable root(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c;
    }
}
