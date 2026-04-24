package com.techpulse.starter.security.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.CallOptions;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ComponentAuthorizationInterceptorTest {

  private static final MethodDescriptor<String, String> METHOD =
      MethodDescriptor.<String, String>newBuilder()
          .setType(MethodDescriptor.MethodType.UNARY)
          .setFullMethodName("techpulse.TestService/Call")
          .setRequestMarshaller(new StringMarshaller())
          .setResponseMarshaller(new StringMarshaller())
          .build();

  @Test
  void enforces_policy_from_principal_callee_and_required_scope() throws Exception {
    assertThat(
            call(
                "gateway", "recommendation", "recommendation:read", List.of("recommendation:read")))
        .isEqualTo("ok");
    assertThat(call("recommendation", "entity-catalog", "entity:read", List.of("entity:read")))
        .isEqualTo("ok");

    assertDenied(() -> call("gateway", "recommendation", "entity:read", List.of("entity:read")));
    assertDenied(
        () ->
            call(
                "unknown",
                "recommendation",
                "recommendation:read",
                List.of("recommendation:read")));
    assertDenied(
        () -> call("gateway", "recommendation", "recommendation:read", List.of("entity:read")));
  }

  private static String call(
      String caller, String callee, String requiredScope, List<String> tokenScopes)
      throws Exception {
    InternalServiceJwtProperties properties = InternalServiceJwtSignerTest.properties(callee);
    ComponentAuthorizationInterceptor authz =
        new ComponentAuthorizationInterceptor(
            properties,
            ComponentAuthorizationPolicyTest.policy(),
            new InternalServiceScopeRegistry(
                Map.of(METHOD.getFullMethodName(), requiredScope), Map.of()));
    String serverName = InProcessServerBuilder.generateName();
    Server server =
        InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(
                ServerInterceptors.interceptForward(
                    service(), List.of(principalInterceptor(caller, callee, tokenScopes), authz)))
            .build()
            .start();
    ManagedChannel channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
    try {
      return ClientCalls.blockingUnaryCall(channel, METHOD, CallOptions.DEFAULT, "ping");
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
    }
  }

  private static void assertDenied(ThrowingCall call) {
    assertThatThrownBy(call::run)
        .isInstanceOf(StatusRuntimeException.class)
        .extracting(error -> ((StatusRuntimeException) error).getStatus().getCode())
        .isEqualTo(Status.Code.PERMISSION_DENIED);
  }

  private static ServerInterceptor principalInterceptor(
      String caller, String callee, List<String> scopes) {
    return new ServerInterceptor() {
      @Override
      public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
          ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        InternalServicePrincipal principal =
            new InternalServicePrincipal(caller, "svc:" + callee, scopes, null, "req-test");
        Context context =
            Context.current()
                .withValue(
                    GrpcInternalAuthServerInterceptor.INTERNAL_SERVICE_PRINCIPAL_CONTEXT_KEY,
                    principal);
        return Contexts.interceptCall(context, call, headers, next);
      }
    };
  }

  private static ServerServiceDefinition service() {
    return ServerServiceDefinition.builder("techpulse.TestService")
        .addMethod(METHOD, new OkHandler())
        .build();
  }

  private interface ThrowingCall {
    void run() throws Exception;
  }

  private static final class OkHandler implements ServerCallHandler<String, String> {
    @Override
    public ServerCall.Listener<String> startCall(
        ServerCall<String, String> call, Metadata headers) {
      call.request(1);
      return new ServerCall.Listener<>() {
        @Override
        public void onMessage(String message) {
          call.sendHeaders(new Metadata());
          call.sendMessage("ok");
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
