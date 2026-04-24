package com.techpulse.starter.security.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

class InternalServiceJwtAuthenticationConverterTest {

  private final InternalServiceJwtAuthenticationConverter converter =
      new InternalServiceJwtAuthenticationConverter();

  @Test
  void maps_claims_authorities_and_principal_details() {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .issuer("techpulse-alpha")
            .subject("svc:gateway")
            .audience(List.of("svc:recommendation"))
            .claim("scope", List.of("recommendation:read", "entity:read"))
            .claim(
                "act",
                Map.of(
                    "type", "cloudflare_access_user",
                    "sub", "cf-sub",
                    "email", "alice@example.com"))
            .claim("request_id", "req-1")
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(300))
            .build();

    AbstractAuthenticationToken token = converter.convert(jwt);

    assertThat(token.getName()).isEqualTo("gateway");
    assertThat(token.getAuthorities())
        .extracting("authority")
        .containsExactlyInAnyOrder(
            "ROLE_INTERNAL_SERVICE", "SCOPE_recommendation:read", "SCOPE_entity:read");
    InternalServicePrincipal principal = (InternalServicePrincipal) token.getDetails();
    assertThat(principal.callerService()).isEqualTo("gateway");
    assertThat(principal.audience()).isEqualTo("svc:recommendation");
    assertThat(principal.scopes()).containsExactly("recommendation:read", "entity:read");
    assertThat(principal.actor().email()).isEqualTo("alice@example.com");
    assertThat(principal.requestId()).isEqualTo("req-1");
  }
}
