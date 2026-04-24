package com.techpulse.starter.security.internal;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

public class InternalServiceJwtDecoderFactory {

  private final InternalServiceJwtProperties properties;

  public InternalServiceJwtDecoderFactory(InternalServiceJwtProperties properties) {
    this.properties = properties;
  }

  public JwtDecoder internalJwtDecoder() {
    NimbusJwtDecoder decoder = new NimbusJwtDecoder(jwtProcessor(loadJwkSet()));
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(Duration.ofSeconds(properties.getClockSkewSeconds())),
            new JwtIssuerValidator(
                InternalServiceJwtProperties.requireNonBlank(properties.getIssuer(), "issuer")),
            this::validateAudience,
            this::validateScopes));
    return decoder;
  }

  private DefaultJWTProcessor<SecurityContext> jwtProcessor(JWKSet jwkSet) {
    JWKSource<SecurityContext> jwkSource = (jwkSelector, context) -> jwkSelector.select(jwkSet);
    JWSKeySelector<SecurityContext> keySelector =
        new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, jwkSource);
    DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
    processor.setJWSKeySelector(keySelector);
    return processor;
  }

  private JWKSet loadJwkSet() {
    String uriValue =
        InternalServiceJwtProperties.requireNonBlank(
            properties.getPublicJwksUri(), "public-jwks-uri");
    URI uri = URI.create(uriValue);
    if (!"file".equalsIgnoreCase(uri.getScheme())) {
      throw new IllegalStateException(
          "techpulse.security.internal.public-jwks-uri must use the file: scheme.");
    }
    try {
      return JWKSet.parse(Files.readString(Path.of(uri)));
    } catch (IOException | java.text.ParseException e) {
      throw new IllegalStateException("Unable to load internal JWT JWKS from " + uriValue, e);
    }
  }

  private OAuth2TokenValidatorResult validateAudience(Jwt jwt) {
    String expectedAudience = properties.requiredAudience();
    List<String> audiences = jwt.getAudience();
    boolean valid =
        audiences.stream()
            .anyMatch(
                audience ->
                    audience.startsWith(properties.getAudiencePrefix())
                        && audience.equals(expectedAudience));
    if (valid) {
      return OAuth2TokenValidatorResult.success();
    }
    return OAuth2TokenValidatorResult.failure(
        new OAuth2Error(
            "invalid_token", "Internal JWT audience must be " + expectedAudience + ".", null));
  }

  private OAuth2TokenValidatorResult validateScopes(Jwt jwt) {
    Object claim = jwt.getClaims().get("scope");
    if (claim instanceof Collection<?> collection
        && collection.stream().anyMatch(String.class::isInstance)) {
      return OAuth2TokenValidatorResult.success();
    }
    return OAuth2TokenValidatorResult.failure(
        new OAuth2Error("invalid_token", "Internal JWT scope claim is required.", null));
  }
}
