package com.techpulse.starter.security.internal;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import java.util.ArrayList;
import java.util.List;

public class GrpcInternalAuthClientInterceptor implements ClientInterceptor {

  static final Metadata.Key<String> INTERNAL_AUTH_HEADER =
      Metadata.Key.of("x-techpulse-internal-auth", Metadata.ASCII_STRING_MARSHALLER);

  private final InternalServiceJwtProperties properties;
  private final InternalServiceJwtSigner signer;

  public GrpcInternalAuthClientInterceptor(
      InternalServiceJwtProperties properties, InternalServiceJwtSigner signer) {
    this.properties = properties;
    this.signer = signer;
  }

  @Override
  public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
      MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
    if (!properties.isEnabled()) {
      return next.newCall(method, callOptions);
    }
    InternalServiceJwtProperties.OutboundTarget target = resolveTarget(method.getFullMethodName());
    return new ForwardingClientCall.SimpleForwardingClientCall<>(
        next.newCall(method, callOptions)) {
      @Override
      public void start(Listener<RespT> responseListener, Metadata headers) {
        if (target == null) {
          throw Status.UNAUTHENTICATED
              .withDescription("No internal auth outbound target configured.")
              .asRuntimeException();
        }
        String token =
            signer.mintToken(
                target.getAudience(),
                target.getScopes(),
                new InternalServicePrincipal.ActorInfo(
                    "service", properties.getServiceName(), null),
                null);
        headers.put(INTERNAL_AUTH_HEADER, token);
        super.start(responseListener, headers);
      }
    };
  }

  private InternalServiceJwtProperties.OutboundTarget resolveTarget(String fullMethodName) {
    for (String key : candidateKeys(fullMethodName)) {
      InternalServiceJwtProperties.OutboundTarget target = properties.getOutbound().get(key);
      if (target != null) {
        return target;
      }
    }
    return null;
  }

  private static List<String> candidateKeys(String fullMethodName) {
    List<String> keys = new ArrayList<>();
    keys.add(fullMethodName);
    if (!fullMethodName.contains("/")) {
      return keys;
    }
    String service = fullMethodName.substring(0, fullMethodName.indexOf('/'));
    keys.add(service);
    String simpleService = service.substring(service.lastIndexOf('.') + 1);
    keys.add(simpleService);
    keys.add(toKebabServiceName(simpleService));
    return keys;
  }

  private static String toKebabServiceName(String serviceName) {
    String withoutSuffix =
        serviceName.endsWith("Service")
            ? serviceName.substring(0, serviceName.length() - "Service".length())
            : serviceName;
    return withoutSuffix.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase();
  }
}
