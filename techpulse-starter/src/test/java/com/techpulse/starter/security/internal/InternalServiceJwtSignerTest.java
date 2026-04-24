package com.techpulse.starter.security.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class InternalServiceJwtSignerTest {

  @Test
  void signs_rs256_token_with_required_claims_and_ttl() throws Exception {
    InternalSecurityTestKeys keys = new InternalSecurityTestKeys();
    InternalServiceJwtProperties properties = properties("gateway");
    Clock clock = Clock.fixed(Instant.parse("2026-04-23T12:00:00Z"), ZoneOffset.UTC);
    InternalServiceJwtSigner signer =
        new InternalServiceJwtSigner(properties, keys.privateKey(), clock);

    String token =
        signer.mintToken(
            "recommendation",
            List.of("recommendation:read"),
            new InternalServicePrincipal.ActorInfo(
                "cloudflare_access_user", "cf-sub", "alice@example.com"),
            "req-123");

    SignedJWT parsed = SignedJWT.parse(token);
    assertThat(parsed.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
    assertThat(parsed.getJWTClaimsSet().getIssuer()).isEqualTo("techpulse-alpha");
    assertThat(parsed.getJWTClaimsSet().getSubject()).isEqualTo("svc:gateway");
    assertThat(parsed.getJWTClaimsSet().getAudience()).containsExactly("svc:recommendation");
    assertThat(parsed.getJWTClaimsSet().getStringListClaim("scope"))
        .containsExactly("recommendation:read");
    assertThat(parsed.getJWTClaimsSet().getStringClaim("request_id")).isEqualTo("req-123");
    assertThat(parsed.getJWTClaimsSet().getIssueTime().toInstant()).isEqualTo(clock.instant());
    assertThat(parsed.getJWTClaimsSet().getExpirationTime().toInstant())
        .isEqualTo(clock.instant().plusSeconds(300));
  }

  static InternalServiceJwtProperties properties(String serviceName) {
    InternalServiceJwtProperties properties = new InternalServiceJwtProperties();
    properties.setEnabled(true);
    properties.setServiceName(serviceName);
    properties.setPrivateKeyEnv("TEST_INTERNAL_PRIVATE_KEY");
    properties.setPublicJwksUri("file:/tmp/internal-jwks.json");
    InternalServiceJwtProperties.OutboundTarget recommendation =
        new InternalServiceJwtProperties.OutboundTarget();
    recommendation.setAudience("svc:recommendation");
    recommendation.setScopes(List.of("recommendation:read"));
    properties.setOutbound(java.util.Map.of("recommendation", recommendation));
    return properties;
  }
}
