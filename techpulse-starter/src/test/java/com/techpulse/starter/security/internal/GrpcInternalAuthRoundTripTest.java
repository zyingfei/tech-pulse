package com.techpulse.starter.security.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCalls;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GrpcInternalAuthRoundTripTest {

  private static final MethodDescriptor<String, String> METHOD =
      MethodDescriptor.<String, String>newBuilder()
          .setType(MethodDescriptor.MethodType.UNARY)
          .setFullMethodName("techpulse.RecommendationService/Get")
          .setRequestMarshaller(new StringMarshaller())
          .setResponseMarshaller(new StringMarshaller())
          .build();

  @TempDir Path tempDir;
  private Server server;
  private ManagedChannel channel;
  private String serverName;

  @AfterEach
  void cleanup() {
    if (channel != null) {
      channel.shutdownNow();
    }
    if (server != null) {
      server.shutdownNow();
    }
  }

  @Test
  void allowed_call_passes() throws Exception {
    InternalSecurityTestKeys keys = new InternalSecurityTestKeys();
    InternalServiceJwtProperties clientProperties = clientProperties();
    InternalServiceJwtSigner signer =
        new InternalServiceJwtSigner(clientProperties, keys.privateKey(), Clock.systemUTC());
    startServer(
        keys, serverProperties("recommendation"), ComponentAuthorizationPolicyTest.policy());

    channel =
        InProcessChannelBuilder.forName(serverName)
            .directExecutor()
            .intercept(new GrpcInternalAuthClientInterceptor(clientProperties, signer))
            .build();

    assertThat(ClientCalls.blockingUnaryCall(channel, METHOD, CallOptions.DEFAULT, "ping"))
        .isEqualTo("ok:ping");
  }

  @Test
  void rejects_wrong_audience_expired_missing_token_and_disallowed_scope() throws Exception {
    InternalSecurityTestKeys keys = new InternalSecurityTestKeys();
    startServer(
        keys, serverProperties("recommendation"), ComponentAuthorizationPolicyTest.policy());

    assertStatus(
        () ->
            callWithToken(
                signer("gateway", keys, Clock.systemUTC())
                    .mintToken("entity-catalog", List.of("recommendation:read"), null, "req")),
        Status.Code.UNAUTHENTICATED);

    assertStatus(
        () ->
            callWithToken(
                signer(
                        "gateway",
                        keys,
                        Clock.fixed(Instant.parse("2026-04-23T00:00:00Z"), ZoneOffset.UTC))
                    .mintToken("recommendation", List.of("recommendation:read"), null, "req")),
        Status.Code.UNAUTHENTICATED);

    assertStatus(this::callWithoutToken, Status.Code.UNAUTHENTICATED);

    assertStatus(
        () ->
            callWithToken(
                signer("gateway", keys, Clock.systemUTC())
                    .mintToken("recommendation", List.of("entity:read"), null, "req")),
        Status.Code.PERMISSION_DENIED);
  }

  private void startServer(
      InternalSecurityTestKeys keys,
      InternalServiceJwtProperties serverProperties,
      ComponentAuthorizationPolicy policy)
      throws Exception {
    Path jwks = tempDir.resolve("internal-jwks.json");
    Files.writeString(jwks, keys.jwks());
    serverProperties.setPublicJwksUri(jwks.toUri().toString());
    InternalServiceJwtDecoderFactory decoderFactory =
        new InternalServiceJwtDecoderFactory(serverProperties);
    GrpcInternalAuthServerInterceptor auth =
        new GrpcInternalAuthServerInterceptor(
            serverProperties,
            decoderFactory.internalJwtDecoder(),
            new InternalServiceJwtAuthenticationConverter());
    ComponentAuthorizationInterceptor authz =
        new ComponentAuthorizationInterceptor(
            serverProperties,
            policy,
            new InternalServiceScopeRegistry(
                Map.of(METHOD.getFullMethodName(), "recommendation:read"), Map.of()));

    serverName = InProcessServerBuilder.generateName();
    server =
        InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(ServerInterceptors.interceptForward(service(), List.of(auth, authz)))
            .build()
            .start();
    channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
  }

  private String callWithToken(String token) {
    ManagedChannel authenticated =
        InProcessChannelBuilder.forName(serverName)
            .directExecutor()
            .intercept(attachToken(token))
            .build();
    try {
      return ClientCalls.blockingUnaryCall(authenticated, METHOD, CallOptions.DEFAULT, "ping");
    } finally {
      authenticated.shutdownNow();
    }
  }

  private String callWithoutToken() {
    return ClientCalls.blockingUnaryCall(channel, METHOD, CallOptions.DEFAULT, "ping");
  }

  private static void assertStatus(ThrowingCall call, Status.Code code) {
    assertThatThrownBy(call::run)
        .isInstanceOf(StatusRuntimeException.class)
        .extracting(error -> ((StatusRuntimeException) error).getStatus().getCode())
        .isEqualTo(code);
  }

  private static ClientInterceptor attachToken(String token) {
    return new ClientInterceptor() {
      @Override
      public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
          MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
        return new ForwardingClientCall.SimpleForwardingClientCall<>(
            next.newCall(method, callOptions)) {
          @Override
          public void start(Listener<RespT> responseListener, Metadata headers) {
            headers.put(GrpcInternalAuthClientInterceptor.INTERNAL_AUTH_HEADER, token);
            super.start(responseListener, headers);
          }
        };
      }
    };
  }

  private static ServerServiceDefinition service() {
    return ServerServiceDefinition.builder("techpulse.RecommendationService")
        .addMethod(METHOD, new EchoHandler())
        .build();
  }

  private InternalServiceJwtSigner signer(
      String serviceName, InternalSecurityTestKeys keys, Clock clock) {
    return new InternalServiceJwtSigner(clientProperties(serviceName), keys.privateKey(), clock);
  }

  private static InternalServiceJwtProperties clientProperties() {
    return clientProperties("gateway");
  }

  private static InternalServiceJwtProperties clientProperties(String serviceName) {
    return InternalServiceJwtSignerTest.properties(serviceName);
  }

  private static InternalServiceJwtProperties serverProperties(String serviceName) {
    InternalServiceJwtProperties properties = InternalServiceJwtSignerTest.properties(serviceName);
    properties.setOutbound(Map.of());
    return properties;
  }

  private interface ThrowingCall {
    void run();
  }

  private static final class EchoHandler implements ServerCallHandler<String, String> {
    @Override
    public ServerCall.Listener<String> startCall(
        ServerCall<String, String> call, Metadata headers) {
      call.request(1);
      return new ServerCall.Listener<>() {
        @Override
        public void onMessage(String message) {
          call.sendHeaders(new Metadata());
          call.sendMessage("ok:" + message);
        }

        @Override
        public void onHalfClose() {
          call.close(Status.OK, new Metadata());
        }
      };
    }
  }

  private static final class StringMarshaller implements MethodDescriptor.Marshaller<String> {
    @Override
    public InputStream stream(String value) {
      return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public String parse(InputStream stream) {
      try {
        return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
