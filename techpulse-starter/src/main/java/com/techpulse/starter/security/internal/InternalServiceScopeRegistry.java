package com.techpulse.starter.security.internal;

import java.util.Map;

public class InternalServiceScopeRegistry {

  private final Map<String, String> grpcScopes;
  private final Map<String, String> httpScopes;

  public InternalServiceScopeRegistry(
      Map<String, String> grpcScopes, Map<String, String> httpScopes) {
    this.grpcScopes = grpcScopes == null ? Map.of() : Map.copyOf(grpcScopes);
    this.httpScopes = httpScopes == null ? Map.of() : Map.copyOf(httpScopes);
  }

  public String grpcScope(String methodFullName) {
    return grpcScopes.get(methodFullName);
  }

  public String httpScope(String path) {
    String exact = httpScopes.get(path);
    if (exact != null) {
      return exact;
    }
    return httpScopes.entrySet().stream()
        .filter(entry -> path.startsWith(entry.getKey()))
        .max(Map.Entry.comparingByKey())
        .map(Map.Entry::getValue)
        .orElse(null);
  }
}
