package com.techpulse.starter.security.internal;

import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;

public class HttpInternalAuthClientFilter {

  public static final String AUDIENCE_ATTRIBUTE = "techpulse.internal.audience";

  private final InternalServiceJwtProperties properties;
  private final InternalServiceJwtSigner signer;

  public HttpInternalAuthClientFilter(
      InternalServiceJwtProperties properties, InternalServiceJwtSigner signer) {
    this.properties = properties;
    this.signer = signer;
  }

  public ExchangeFilterFunction exchangeFilterFunction() {
    return (request, next) -> {
      if (!properties.isEnabled()) {
        return next.exchange(request);
      }
      String audienceOrCallee =
          request.attribute(AUDIENCE_ATTRIBUTE).map(Object::toString).orElse(null);
      InternalServiceJwtProperties.OutboundTarget target = resolveTarget(audienceOrCallee);
      if (target == null) {
        return next.exchange(request);
      }
      String token =
          signer.mintToken(
              target.getAudience(),
              target.getScopes(),
              new InternalServicePrincipal.ActorInfo("service", properties.getServiceName(), null),
              null);
      ClientRequest authenticated =
          ClientRequest.from(request).headers(headers -> headers.setBearerAuth(token)).build();
      return next.exchange(authenticated);
    };
  }

  private InternalServiceJwtProperties.OutboundTarget resolveTarget(String audienceOrCallee) {
    if (audienceOrCallee == null || audienceOrCallee.isBlank()) {
      return null;
    }
    InternalServiceJwtProperties.OutboundTarget byKey =
        properties.getOutbound().get(audienceOrCallee);
    if (byKey != null) {
      return byKey;
    }
    return properties.getOutbound().values().stream()
        .filter(target -> audienceOrCallee.equals(target.getAudience()))
        .findFirst()
        .orElse(null);
  }
}
