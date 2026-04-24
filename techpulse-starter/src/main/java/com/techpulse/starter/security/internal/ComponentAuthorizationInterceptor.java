package com.techpulse.starter.security.internal;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

public class ComponentAuthorizationInterceptor implements ServerInterceptor, WebFilter {

  private final InternalServiceJwtProperties properties;
  private final ComponentAuthorizationPolicy policy;
  private final InternalServiceScopeRegistry scopeRegistry;

  public ComponentAuthorizationInterceptor(
      InternalServiceJwtProperties properties,
      ComponentAuthorizationPolicy policy,
      InternalServiceScopeRegistry scopeRegistry) {
    this.properties = properties;
    this.policy = policy;
    this.scopeRegistry = scopeRegistry;
  }

  @Override
  public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
      ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
    InternalServicePrincipal principal =
        GrpcInternalAuthServerInterceptor.INTERNAL_SERVICE_PRINCIPAL_CONTEXT_KEY.get();
    if (principal == null) {
      call.close(
          Status.UNAUTHENTICATED.withDescription("Missing internal auth principal."),
          new Metadata());
      return new ServerCall.Listener<>() {};
    }
    String requiredScope = scopeRegistry.grpcScope(call.getMethodDescriptor().getFullMethodName());
    if (!isAuthorized(principal, requiredScope)) {
      call.close(
          Status.PERMISSION_DENIED.withDescription("Internal call is not authorized."),
          new Metadata());
      return new ServerCall.Listener<>() {};
    }
    return next.startCall(call, headers);
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    String requiredScope =
        scopeRegistry.httpScope(exchange.getRequest().getPath().pathWithinApplication().value());
    return exchange
        .getPrincipal()
        .ofType(JwtAuthenticationToken.class)
        .map(JwtAuthenticationToken::getDetails)
        .ofType(InternalServicePrincipal.class)
        .filter(principal -> isAuthorized(principal, requiredScope))
        .flatMap(principal -> chain.filter(exchange))
        .switchIfEmpty(deny(exchange));
  }

  private static Mono<Void> deny(ServerWebExchange exchange) {
    exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
    return exchange.getResponse().setComplete();
  }

  private boolean isAuthorized(InternalServicePrincipal principal, String requiredScope) {
    return principal.scopes().contains(requiredScope)
        && policy.isAllowed(principal.callerService(), properties.getServiceName(), requiredScope);
  }
}
