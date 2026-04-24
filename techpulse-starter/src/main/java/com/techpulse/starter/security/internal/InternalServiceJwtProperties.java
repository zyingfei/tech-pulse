package com.techpulse.starter.security.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("techpulse.security.internal")
public class InternalServiceJwtProperties {

  private boolean enabled;
  private String serviceName;
  private String issuer = "techpulse-alpha";
  private String privateKeyEnv;
  private String publicJwksUri;
  private String audiencePrefix = "svc:";
  private long ttlSeconds = 300;
  private long clockSkewSeconds = 30;
  private Map<String, OutboundTarget> outbound = new LinkedHashMap<>();
  private Map<String, String> grpcScopes = new LinkedHashMap<>();
  private Map<String, String> httpScopes = new LinkedHashMap<>();

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public String getServiceName() {
    return serviceName;
  }

  public void setServiceName(String serviceName) {
    this.serviceName = serviceName;
  }

  public String getIssuer() {
    return issuer;
  }

  public void setIssuer(String issuer) {
    this.issuer = issuer;
  }

  public String getPrivateKeyEnv() {
    return privateKeyEnv;
  }

  public void setPrivateKeyEnv(String privateKeyEnv) {
    this.privateKeyEnv = privateKeyEnv;
  }

  public String getPublicJwksUri() {
    return publicJwksUri;
  }

  public void setPublicJwksUri(String publicJwksUri) {
    this.publicJwksUri = publicJwksUri;
  }

  public String getAudiencePrefix() {
    return audiencePrefix;
  }

  public void setAudiencePrefix(String audiencePrefix) {
    this.audiencePrefix = audiencePrefix;
  }

  public long getTtlSeconds() {
    return ttlSeconds;
  }

  public void setTtlSeconds(long ttlSeconds) {
    this.ttlSeconds = ttlSeconds;
  }

  public long getClockSkewSeconds() {
    return clockSkewSeconds;
  }

  public void setClockSkewSeconds(long clockSkewSeconds) {
    this.clockSkewSeconds = clockSkewSeconds;
  }

  public Map<String, OutboundTarget> getOutbound() {
    return outbound;
  }

  public void setOutbound(Map<String, OutboundTarget> outbound) {
    this.outbound = outbound == null ? new LinkedHashMap<>() : new LinkedHashMap<>(outbound);
  }

  public Map<String, String> getGrpcScopes() {
    return grpcScopes;
  }

  public void setGrpcScopes(Map<String, String> grpcScopes) {
    this.grpcScopes = grpcScopes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(grpcScopes);
  }

  public Map<String, String> getHttpScopes() {
    return httpScopes;
  }

  public void setHttpScopes(Map<String, String> httpScopes) {
    this.httpScopes = httpScopes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(httpScopes);
  }

  public String requiredAudience() {
    return requireNonBlank(audiencePrefix, "audience-prefix")
        + requireNonBlank(serviceName, "service-name");
  }

  String subject() {
    return requireNonBlank(audiencePrefix, "audience-prefix")
        + requireNonBlank(serviceName, "service-name");
  }

  static String requireNonBlank(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("techpulse.security.internal." + field + " must be set.");
    }
    return value;
  }

  public static class OutboundTarget {
    private String audience;
    private List<String> scopes = List.of();

    public String getAudience() {
      return audience;
    }

    public void setAudience(String audience) {
      this.audience = audience;
    }

    public List<String> getScopes() {
      return scopes;
    }

    public void setScopes(List<String> scopes) {
      this.scopes = scopes == null ? List.of() : List.copyOf(scopes);
    }
  }
}
