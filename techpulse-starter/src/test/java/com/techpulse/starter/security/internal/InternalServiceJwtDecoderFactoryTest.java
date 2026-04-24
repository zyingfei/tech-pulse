package com.techpulse.starter.security.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

class InternalServiceJwtDecoderFactoryTest {

  @TempDir Path tempDir;

  @Test
  void accepts_valid_token() throws Exception {
    InternalSecurityTestKeys keys = new InternalSecurityTestKeys();
    InternalServiceJwtProperties verifier = verifierProperties(keys, "recommendation");
    String token =
        signer("gateway", keys, Clock.systemUTC())
            .mintToken("recommendation", List.of("recommendation:read"), null, "req-1");

    Jwt jwt = decoder(verifier).decode(token);

    assertThat(jwt.getClaimAsString("iss")).isEqualTo("techpulse-alpha");
    assertThat(jwt.getSubject()).isEqualTo("svc:gateway");
    assertThat(jwt.getAudience()).containsExactly("svc:recommendation");
  }

  @Test
  void rejects_wrong_issuer_wrong_audience_expired_and_missing_scope() throws Exception {
    InternalSecurityTestKeys keys = new InternalSecurityTestKeys();
    InternalServiceJwtProperties verifier = verifierProperties(keys, "recommendation");
    JwtDecoder decoder = decoder(verifier);

    InternalServiceJwtProperties wrongIssuerProperties = signerProperties("gateway");
    wrongIssuerProperties.setIssuer("other-issuer");
    assertThatThrownBy(
            () ->
                decoder.decode(
                    new InternalServiceJwtSigner(
                            wrongIssuerProperties, keys.privateKey(), Clock.systemUTC())
                        .mintToken(
                            "recommendation", List.of("recommendation:read"), null, "req-1")))
        .isInstanceOf(RuntimeException.class);

    InternalServiceJwtProperties wrongAudienceProperties = signerProperties("gateway");
    InternalServiceJwtProperties.OutboundTarget wrongAudience =
        new InternalServiceJwtProperties.OutboundTarget();
    wrongAudience.setAudience("svc:entity-catalog");
    wrongAudience.setScopes(List.of("recommendation:read"));
    wrongAudienceProperties.setOutbound(Map.of("recommendation", wrongAudience));
    assertThatThrownBy(
            () ->
                decoder.decode(
                    new InternalServiceJwtSigner(
                            wrongAudienceProperties, keys.privateKey(), Clock.systemUTC())
                        .mintToken(
                            "recommendation", List.of("recommendation:read"), null, "req-1")))
        .isInstanceOf(RuntimeException.class);

    assertThatThrownBy(
            () ->
                decoder.decode(
                    signer(
                            "gateway",
                            keys,
                            Clock.fixed(Instant.parse("2026-04-23T00:00:00Z"), ZoneOffset.UTC))
                        .mintToken(
                            "recommendation", List.of("recommendation:read"), null, "req-1")))
        .isInstanceOf(RuntimeException.class);

    assertThatThrownBy(
            () ->
                decoder.decode(
                    signer("gateway", keys, Clock.systemUTC())
                        .mintToken("recommendation", List.of(), null, "req-1")))
        .isInstanceOf(RuntimeException.class);
  }

  private JwtDecoder decoder(InternalServiceJwtProperties verifier) {
    return new InternalServiceJwtDecoderFactory(verifier).internalJwtDecoder();
  }

  private InternalServiceJwtSigner signer(
      String serviceName, InternalSecurityTestKeys keys, Clock clock) {
    return new InternalServiceJwtSigner(signerProperties(serviceName), keys.privateKey(), clock);
  }

  private InternalServiceJwtProperties verifierProperties(
      InternalSecurityTestKeys keys, String serviceName) throws Exception {
    Path jwks = tempDir.resolve("internal-jwks.json");
    Files.writeString(jwks, keys.jwks());
    InternalServiceJwtProperties properties = signerProperties(serviceName);
    properties.setPublicJwksUri(jwks.toUri().toString());
    return properties;
  }

  private static InternalServiceJwtProperties signerProperties(String serviceName) {
    return InternalServiceJwtSignerTest.properties(serviceName);
  }
}
