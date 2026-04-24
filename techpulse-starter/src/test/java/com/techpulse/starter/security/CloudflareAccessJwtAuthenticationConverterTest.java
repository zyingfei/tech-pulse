package com.techpulse.starter.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

class CloudflareAccessJwtAuthenticationConverterTest {

    private final CloudflareAccessJwtAuthenticationConverter converter =
            new CloudflareAccessJwtAuthenticationConverter();

    @Test
    void regular_user_token_maps_to_ROLE_USER_and_email_name() {
        Jwt jwt = baseJwt().claim("email", "alice@example.com").build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        assertThat(token.getName()).isEqualTo("alice@example.com");
        assertThat(token.getAuthorities()).extracting("authority").contains("ROLE_USER");
        TechPulsePrincipal principal = (TechPulsePrincipal) token.getDetails();
        assertThat(principal.email()).isEqualTo("alice@example.com");
        assertThat(principal.subject()).isEqualTo("cf-sub-1");
        assertThat(principal.serviceToken()).isFalse();
    }

    @Test
    void service_token_maps_to_ROLE_SERVICE_TOKEN_and_subject_name() {
        Jwt jwt = baseJwt().claim("type", "service_token").subject("automation-ci").build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        assertThat(token.getName()).isEqualTo("automation-ci");
        assertThat(token.getAuthorities())
                .extracting("authority")
                .contains("ROLE_SERVICE_TOKEN")
                .doesNotContain("ROLE_USER");
        TechPulsePrincipal principal = (TechPulsePrincipal) token.getDetails();
        assertThat(principal.serviceToken()).isTrue();
    }

    @Test
    void groups_claim_maps_to_role_authorities_normalized() {
        Jwt jwt =
                baseJwt()
                        .claim("email", "admin@example.com")
                        .claim("groups", List.of("alpha testers", "admins", ""))
                        .build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        assertThat(token.getAuthorities())
                .extracting("authority")
                .contains("ROLE_USER", "ROLE_ALPHA_TESTERS", "ROLE_ADMINS")
                // Blank group entry skipped.
                .doesNotContain("ROLE_");
    }

    @Test
    void missing_email_falls_back_to_subject_as_name() {
        Jwt jwt = baseJwt().subject("sub-only").build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        assertThat(token.getName()).isEqualTo("sub-only");
        TechPulsePrincipal principal = (TechPulsePrincipal) token.getDetails();
        assertThat(principal.email()).isNull();
    }

    @Test
    void issued_at_and_expires_at_propagate_to_principal() {
        Instant now = Instant.parse("2026-04-23T10:00:00Z");
        Instant exp = now.plusSeconds(600);
        Jwt jwt = baseJwt().issuedAt(now).expiresAt(exp).claim("email", "a@b.c").build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        TechPulsePrincipal principal = (TechPulsePrincipal) token.getDetails();
        assertThat(principal.issuedAt()).isEqualTo(now);
        assertThat(principal.expiresAt()).isEqualTo(exp);
    }

    private static Jwt.Builder baseJwt() {
        return Jwt.withTokenValue("token-value")
                .header("alg", "RS256")
                .subject("cf-sub-1")
                .claim("aud", "cf-aud-1")
                .claims(claims -> claims.putIfAbsent("iss", "https://team.cloudflareaccess.com"))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60));
    }

    @Test
    void convert_handles_missing_groups_claim_cleanly() {
        Jwt jwt = baseJwt().claim("email", "nogroups@example.com").build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        TechPulsePrincipal principal = (TechPulsePrincipal) token.getDetails();
        assertThat(principal.groups()).isEmpty();
        assertThat(token.getAuthorities())
                .extracting("authority")
                .containsExactlyInAnyOrder("ROLE_USER");
    }

    @Test
    void convert_handles_null_claims_map_without_npe() {
        // Sanity check: Jwt with minimum fields shouldn't crash the converter.
        Jwt jwt =
                Jwt.withTokenValue("v")
                        .header("alg", "RS256")
                        .subject("s1")
                        .claim("fallback", Map.of())
                        .build();

        AbstractAuthenticationToken token = converter.convert(jwt);

        assertThat(token).isNotNull();
        assertThat(((TechPulsePrincipal) token.getDetails()).subject()).isEqualTo("s1");
    }
}
