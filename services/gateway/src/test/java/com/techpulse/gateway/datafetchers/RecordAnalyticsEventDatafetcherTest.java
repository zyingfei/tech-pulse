package com.techpulse.gateway.datafetchers;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.techpulse.gateway.generated.types.AnalyticsEventInput;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.streaming.RecordUserEventRequest;
import com.techpulse.proto.streaming.RecordUserEventResponse;
import com.techpulse.proto.streaming.StreamingSignalServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// The generated gRPC BlockingStub is final, so Mockito cannot mock it directly.
// We stand up an in-process gRPC server with a stub streaming-signal impl and
// let the datafetcher hit it through a real blocking stub.
class RecordAnalyticsEventDatafetcherTest {

    private Server server;
    private ManagedChannel channel;
    private InternalGrpcClients grpcClients;

    @BeforeEach
    void setUp() throws Exception {
        String name = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(name)
                        .directExecutor()
                        .addService(
                                new StreamingSignalServiceGrpc.StreamingSignalServiceImplBase() {
                                    @Override
                                    public void recordUserEvent(
                                            RecordUserEventRequest request,
                                            StreamObserver<RecordUserEventResponse> obs) {
                                        obs.onNext(
                                                RecordUserEventResponse.newBuilder()
                                                        .setEventId("evt-1")
                                                        .setStatus("accepted")
                                                        .build());
                                        obs.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        grpcClients = mock(InternalGrpcClients.class);
        when(grpcClients.getStreamingSignalServiceStub())
                .thenReturn(StreamingSignalServiceGrpc.newBlockingStub(channel));
    }

    @AfterEach
    void tearDown() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void recordAnalyticsEvent_emitsObservation_withSafeLowCardinalityAttributes() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        RecordAnalyticsEventDatafetcher fetcher =
                new RecordAnalyticsEventDatafetcher(grpcClients, registry);

        AnalyticsEventInput input = new AnalyticsEventInput();
        input.setVisitorId("visitor-1");
        input.setSessionId("session-1");
        input.setEventType("card_click");
        input.setEntityId("postgres");
        input.setSource("browser_sidepanel");
        input.setQuery("");
        input.setOccurredAt("2026-04-22T00:00:00Z");
        input.setPayloadJson("{}");

        fetcher.recordAnalyticsEvent(input);

        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.analytics.record_event")
                .that()
                .hasLowCardinalityKeyValue("tp.event_type", "card_click")
                .hasLowCardinalityKeyValue("tp.surface", "browser_sidepanel")
                .hasBeenStopped();
    }

    @Test
    void recordAnalyticsEvent_unknownEventType_fallsBackToUnknownTag() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        RecordAnalyticsEventDatafetcher fetcher =
                new RecordAnalyticsEventDatafetcher(grpcClients, registry);

        AnalyticsEventInput input = new AnalyticsEventInput();
        // Leave eventType / source unset: the span must still emit without
        // blowing cardinality on unbounded strings.
        input.setVisitorId("visitor-1");
        input.setSessionId("session-1");
        input.setEntityId("postgres");
        input.setQuery("");
        input.setOccurredAt("2026-04-22T00:00:00Z");
        input.setPayloadJson("{}");

        fetcher.recordAnalyticsEvent(input);

        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.analytics.record_event")
                .that()
                .hasLowCardinalityKeyValue("tp.event_type", "unknown")
                .hasLowCardinalityKeyValue("tp.surface", "unknown");
    }
}
