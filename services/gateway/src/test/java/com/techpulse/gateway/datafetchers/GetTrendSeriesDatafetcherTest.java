package com.techpulse.gateway.datafetchers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.gateway.generated.types.TrendSeriesResult;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.trend.GetTrendSeriesRequest;
import com.techpulse.proto.trend.GetTrendSeriesResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GetTrendSeriesDatafetcherTest {
    private ManagedChannel channel;
    private Server server;

    @AfterEach
    void tearDown() {
        if (channel != null) channel.shutdownNow();
        if (server != null) server.shutdownNow();
    }

    @Test
    void windowFromInstantLiteralIsForwardedAsStartAt() throws Exception {
        // DateTimeScalar.parseLiteral returns Instant — the datafetcher must accept it.
        Instant from = Instant.parse("2010-01-01T00:00:00Z");
        Instant to = Instant.parse("2011-01-01T00:00:00Z");
        GetTrendSeriesRequest captured =
                invokeAndCaptureRequest(Map.of("from", from, "to", to, "granularity", "WEEK"));

        assertThat(captured.hasStartAt()).isTrue();
        assertThat(captured.getStartAt().getSeconds()).isEqualTo(from.getEpochSecond());
        assertThat(captured.hasEndAt()).isTrue();
        assertThat(captured.getEndAt().getSeconds()).isEqualTo(to.getEpochSecond());
        assertThat(captured.getGranularityKey()).isEqualTo("WEEK");
    }

    @Test
    void windowFromOffsetDateTimeIsForwardedAsStartAt() throws Exception {
        // graphql-java-extended-scalars DateTime returns OffsetDateTime.
        OffsetDateTime from = OffsetDateTime.of(2015, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        OffsetDateTime to = OffsetDateTime.of(2015, 6, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        GetTrendSeriesRequest captured =
                invokeAndCaptureRequest(Map.of("from", from, "to", to, "granularity", "DAY"));

        assertThat(captured.hasStartAt()).isTrue();
        assertThat(captured.getStartAt().getSeconds()).isEqualTo(from.toEpochSecond());
        assertThat(captured.hasEndAt()).isTrue();
    }

    @Test
    void windowFromStringIsForwardedAsStartAt() throws Exception {
        GetTrendSeriesRequest captured =
                invokeAndCaptureRequest(
                        Map.of(
                                "from",
                                "2010-01-01T00:00:00Z",
                                "to",
                                "2011-01-01T00:00:00Z",
                                "granularity",
                                "WEEK"));

        assertThat(captured.hasStartAt()).isTrue();
        assertThat(captured.hasEndAt()).isTrue();
    }

    @Test
    void nullWindowOmitsStartAndEnd() throws Exception {
        GetTrendSeriesRequest captured = invokeAndCaptureRequest(null);

        assertThat(captured.hasStartAt()).isFalse();
        assertThat(captured.hasEndAt()).isFalse();
    }

    private GetTrendSeriesRequest invokeAndCaptureRequest(Map<String, Object> window)
            throws Exception {
        AtomicReference<GetTrendSeriesRequest> captured = new AtomicReference<>();
        String name = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(name)
                        .directExecutor()
                        .addService(
                                new TrendServiceGrpc.TrendServiceImplBase() {
                                    @Override
                                    public void getTrendSeries(
                                            GetTrendSeriesRequest request,
                                            StreamObserver<GetTrendSeriesResponse>
                                                    responseObserver) {
                                        captured.set(request);
                                        responseObserver.onNext(
                                                GetTrendSeriesResponse.newBuilder().build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();

        InternalGrpcClients clients = mock(InternalGrpcClients.class);
        when(clients.getTrendServiceStub()).thenReturn(TrendServiceGrpc.newBlockingStub(channel));

        RequestContextFactory ctxFactory = mock(RequestContextFactory.class);
        when(ctxFactory.create()).thenReturn(RequestContext.newBuilder().setRequestId("t").build());
        when(ctxFactory.schemaVersion()).thenReturn(new SchemaVersion());

        GetTrendSeriesDatafetcher fetcher = new GetTrendSeriesDatafetcher(clients, ctxFactory);
        TrendSeriesResult result = fetcher.getTrendSeries("python", window);
        assertThat(result).isNotNull();
        return captured.get();
    }
}
