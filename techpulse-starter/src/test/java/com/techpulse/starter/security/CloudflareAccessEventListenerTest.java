package com.techpulse.starter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class CloudflareAccessEventListenerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final SecurityMetrics metrics = new SecurityMetrics(registry);
    private final CloudflareAccessEventListener listener = new CloudflareAccessEventListener(metrics);

    @Test
    void successful_cloudflare_access_auth_increments_success_counter() {
        Jwt jwt =
                Jwt.withTokenValue("tok")
                        .header("alg", "RS256")
                        .subject("cf-sub")
                        .issuedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(60))
                        .build();
        JwtAuthenticationToken token =
                new JwtAuthenticationToken(jwt, List.of(), "alice@example.com");
        token.setDetails(
                new TechPulsePrincipal(
                        "alice@example.com",
                        "cf-sub",
                        false,
                        Instant.now(),
                        Instant.now().plusSeconds(60),
                        List.of()));

        listener.onSuccess(new AuthenticationSuccessEvent(token));

        assertThat(registry.counter("techpulse.security.access.auth", "result", "success", "reason", "success").count())
                .isEqualTo(1.0d);
    }

    @Test
    void non_cloudflare_success_is_ignored() {
        Authentication other = mock(Authentication.class);
        when(other.getDetails()).thenReturn(Map.of("notAPrincipal", true));

        listener.onSuccess(new AuthenticationSuccessEvent(other));

        assertThat(registry.find("techpulse.security.access.auth").counters()).isEmpty();
    }

    @Test
    void expired_token_failure_is_classified() {
        AuthenticationException ex =
                new InvalidBearerTokenException(
                        "Invalid token",
                        new JwtValidationException(
                                "JWT expired",
                                OAuth2TokenValidatorResult.failure(
                                                new OAuth2Error(
                                                        "invalid_token",
                                                        "Jwt expired at 2020-01-01",
                                                        null))
                                        .getErrors()));

        listener.onFailure(new AuthenticationFailureBadCredentialsEvent(mock(Authentication.class), ex));

        assertThat(registry.counter("techpulse.security.access.auth", "result", "failure", "reason", "expired").count())
                .isEqualTo(1.0d);
    }

    @Test
    void audience_mismatch_is_classified() {
        AuthenticationException ex =
                new InvalidBearerTokenException(
                        "Invalid token",
                        new JwtValidationException(
                                "aud mismatch",
                                OAuth2TokenValidatorResult.failure(
                                                new OAuth2Error(
                                                        "invalid_token",
                                                        "The required audience is missing",
                                                        null))
                                        .getErrors()));

        listener.onFailure(new AuthenticationFailureBadCredentialsEvent(mock(Authentication.class), ex));

        assertThat(registry.counter("techpulse.security.access.auth", "result", "failure", "reason", "aud_mismatch").count())
                .isEqualTo(1.0d);
    }

    @Test
    void unknown_failure_lands_in_other_bucket() {
        AuthenticationException ex =
                new InvalidBearerTokenException("weird") {
                    @Override
                    public synchronized Throwable getCause() {
                        return null;
                    }
                };

        listener.onFailure(new AuthenticationFailureBadCredentialsEvent(mock(Authentication.class), ex));

        assertThat(registry.counter("techpulse.security.access.auth", "result", "failure", "reason", "other").count())
                .isEqualTo(1.0d);
    }

    @Test
    void unclassified_validator_description_lands_in_other_bucket() {
        // Makes sure we don't misclassify a generic error description as one
        // of the specific reason tags.
        AuthenticationException ex =
                new InvalidBearerTokenException(
                        "Invalid token",
                        new JwtValidationException(
                                "unclassified",
                                OAuth2TokenValidatorResult.failure(
                                                new OAuth2Error(
                                                        "invalid_token", "generic problem", null))
                                        .getErrors()));

        listener.onFailure(new AuthenticationFailureBadCredentialsEvent(mock(Authentication.class), ex));

        assertThat(registry.counter("techpulse.security.access.auth", "result", "failure", "reason", "other").count())
                .isEqualTo(1.0d);
    }
}
