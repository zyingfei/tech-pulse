package com.techpulse.starter.security.internal;

import java.util.List;

public record InternalServicePrincipal(
    String callerService, String audience, List<String> scopes, ActorInfo actor, String requestId) {

  public InternalServicePrincipal {
    scopes = scopes == null ? List.of() : List.copyOf(scopes);
  }

  public record ActorInfo(String type, String sub, String email) {}
}
