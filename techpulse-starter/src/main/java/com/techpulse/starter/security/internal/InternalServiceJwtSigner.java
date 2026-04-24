package com.techpulse.starter.security.internal;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.springframework.core.env.Environment;

public class InternalServiceJwtSigner {

  private final InternalServiceJwtProperties properties;
  private final Clock clock;
  private final RSAPrivateKey privateKey;

  public InternalServiceJwtSigner(
      InternalServiceJwtProperties properties, Environment environment) {
    this(properties, environment, Clock.systemUTC());
  }

  public InternalServiceJwtSigner(
      InternalServiceJwtProperties properties, Environment environment, Clock clock) {
    this(properties, loadPrivateKey(properties, environment), clock);
  }

  InternalServiceJwtSigner(
      InternalServiceJwtProperties properties, RSAPrivateKey privateKey, Clock clock) {
    this.properties = properties;
    this.privateKey = privateKey;
    this.clock = clock;
  }

  public String mintToken(
      String callee,
      List<String> scopes,
      InternalServicePrincipal.ActorInfo actor,
      String requestId) {
    Instant issuedAt = clock.instant();
    Instant expiresAt = issuedAt.plusSeconds(properties.getTtlSeconds());
    String audience = resolveAudience(callee);
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(InternalServiceJwtProperties.requireNonBlank(properties.getIssuer(), "issuer"))
            .subject(properties.subject())
            .audience(audience)
            .claim("scope", scopes == null ? List.of() : List.copyOf(scopes))
            .claim("act", actorClaims(actor))
            .claim("request_id", requestId)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .build();

    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(), claims);
    try {
      jwt.sign(new RSASSASigner(privateKey));
    } catch (JOSEException e) {
      throw new IllegalStateException("Unable to sign internal service JWT.", e);
    }
    return jwt.serialize();
  }

  private String resolveAudience(String callee) {
    String nonBlankCallee = InternalServiceJwtProperties.requireNonBlank(callee, "callee");
    InternalServiceJwtProperties.OutboundTarget target =
        properties.getOutbound().get(nonBlankCallee);
    if (target != null && target.getAudience() != null && !target.getAudience().isBlank()) {
      return target.getAudience();
    }
    if (nonBlankCallee.startsWith(properties.getAudiencePrefix())) {
      return nonBlankCallee;
    }
    return properties.getAudiencePrefix() + nonBlankCallee;
  }

  private static Map<String, String> actorClaims(InternalServicePrincipal.ActorInfo actor) {
    if (actor == null) {
      return Map.of();
    }
    return Map.of(
        "type", nullToBlank(actor.type()),
        "sub", nullToBlank(actor.sub()),
        "email", nullToBlank(actor.email()));
  }

  private static String nullToBlank(String value) {
    return value == null ? "" : value;
  }

  private static RSAPrivateKey loadPrivateKey(
      InternalServiceJwtProperties properties, Environment environment) {
    String envName =
        InternalServiceJwtProperties.requireNonBlank(
            properties.getPrivateKeyEnv(), "private-key-env");
    String pem = environment.getProperty(envName);
    if (pem == null || pem.isBlank()) {
      pem = System.getenv(envName);
    }
    if (pem == null || pem.isBlank()) {
      throw new IllegalStateException(
          "Environment variable " + envName + " must contain the internal JWT private key.");
    }
    try {
      String normalized =
          pem.replace("\\n", "\n")
              .replace("-----BEGIN PRIVATE KEY-----", "")
              .replace("-----END PRIVATE KEY-----", "")
              .replaceAll("\\s", "");
      byte[] der = Base64.getDecoder().decode(normalized);
      return (RSAPrivateKey)
          KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new IllegalStateException("Unable to parse internal JWT private key.", e);
    }
  }
}
