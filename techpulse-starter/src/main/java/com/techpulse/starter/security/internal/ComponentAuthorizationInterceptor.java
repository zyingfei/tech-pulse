package com.techpulse.starter.security.internal;

import com.techpulse.starter.security.SecurityMetrics;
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
  private final SecurityMetrics securityMetrics;

  public ComponentAuthorizationInterceptor(
      InternalServiceJwtProperties properties,
      ComponentAuthorizationPolicy policy,
      InternalServiceScopeRegistry scopeRegistry) {
    this(properties, policy, scopeRegistry, null);
  }

  public ComponentAuthorizationInterceptor(
      InternalServiceJwtProperties properties,
      ComponentAuthorizationPolicy policy,
      InternalServiceScopeRegistry scopeRegistry,
      SecurityMetrics securityMetrics) {
    this.properties = properties;
    this.policy = policy;
    this.scopeRegistry = scopeRegistry;
    this.securityMetrics = securityMetrics;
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
    String rpcMethod = call.getMethodDescriptor().getFullMethodName();
    String requiredScope = scopeRegistry.grpcScope(rpcMethod);
    if (!isAuthorized(principal, requiredScope)) {
      recordDenial(principal.callerService(), rpcMethod);
      call.close(
          Status.PERMISSION_DENIED.withDescription("Internal call is not authorized."),
          new Metadata());
      return new ServerCall.Listener<>() {};
    }
    return next.startCall(call, headers);
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    String path = exchange.getRequest().getPath().pathWithinApplication().value();
    String requiredScope = scopeRegistry.httpScope(path);
    return exchange
        .getPrincipal()
        .ofType(JwtAuthenticationToken.class)
        .map(JwtAuthenticationToken::getDetails)
        .ofType(InternalServicePrincipal.class)
        .flatMap(
            principal -> {
              if (!isAuthorized(principal, requiredScope)) {
                recordDenial(principal.callerService(), path);
                return deny(exchange);
              }
              return chain.filter(exchange);
            })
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

  private void recordDenial(String caller, String rpc) {
    if (securityMetrics == null) {
      return;
    }
    securityMetrics.authorizationDenial(caller, properties.getServiceName(), rpc).increment();
  }
}
