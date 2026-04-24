package com.techpulse.starter.security.internal;

import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

public class GrpcInternalAuthServerInterceptor implements ServerInterceptor {

  public static final Context.Key<InternalServicePrincipal> INTERNAL_SERVICE_PRINCIPAL_CONTEXT_KEY =
      Context.key("techpulse-internal-service-principal");

  private final InternalServiceJwtProperties properties;
  private final JwtDecoder decoder;
  private final Converter<Jwt, AbstractAuthenticationToken> converter;

  public GrpcInternalAuthServerInterceptor(
      InternalServiceJwtProperties properties,
      JwtDecoder decoder,
      Converter<Jwt, AbstractAuthenticationToken> converter) {
    this.properties = properties;
    this.decoder = decoder;
    this.converter = converter;
  }

  @Override
  public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
      ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
    if (!properties.isEnabled()) {
      return next.startCall(call, headers);
    }
    String token = headers.get(GrpcInternalAuthClientInterceptor.INTERNAL_AUTH_HEADER);
    if (token == null || token.isBlank()) {
      call.close(
          Status.UNAUTHENTICATED.withDescription("Missing internal auth token."), new Metadata());
      return new ServerCall.Listener<>() {};
    }
    try {
      Jwt jwt = decoder.decode(token);
      AbstractAuthenticationToken authentication = converter.convert(jwt);
      if (!(authentication.getDetails() instanceof InternalServicePrincipal principal)) {
        call.close(
            Status.UNAUTHENTICATED.withDescription("Invalid internal auth principal."),
            new Metadata());
        return new ServerCall.Listener<>() {};
      }
      Context context =
          Context.current().withValue(INTERNAL_SERVICE_PRINCIPAL_CONTEXT_KEY, principal);
      return Contexts.interceptCall(context, call, headers, next);
    } catch (RuntimeException e) {
      call.close(
          Status.UNAUTHENTICATED.withDescription("Invalid internal auth token."), new Metadata());
      return new ServerCall.Listener<>() {};
    }
  }
}
