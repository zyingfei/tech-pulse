package com.techpulse.starter.security;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The authenticated external caller behind a request reaching the gateway.
 *
 * <p>Populated by {@link CloudflareAccessJwtAuthenticationConverter} from claims in a validated
 * Cloudflare Access JWT. Attached to the Spring Security {@code Authentication} as the principal,
 * and exposed to DGS data fetchers through a custom context builder in the gateway.
 *
 * <p>No raw JWT, cookie value, or signing material is ever stored here — only claim subjects safe
 * for logs and observability spans.
 */
public record TechPulsePrincipal(
        String email,
        String subject,
        boolean serviceToken,
        Instant issuedAt,
        Instant expiresAt,
        List<String> groups) {

    public TechPulsePrincipal {
        groups = groups == null ? List.of() : List.copyOf(groups);
        Objects.requireNonNull(subject, "subject");
    }

    public String displayName() {
        return email == null || email.isBlank() ? subject : email;
    }
}
