package com.techpulse.streaming.signal.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.techpulse.proto.streaming.RecordUserEventRequest;
import com.techpulse.proto.streaming.RecordUserEventResponse;
import com.techpulse.proto.streaming.UserEventEnvelope;
import com.techpulse.streaming.signal.kafka.UserEventPublisher;
import io.grpc.stub.StreamObserver;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistryAssert;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class StreamingSignalServiceImplTest {

    @Test
    void recordUserEvent_emitsObservation_withEventTypeAndSurface() {
        UserEventPublisher publisher = mock(UserEventPublisher.class);
        when(publisher.publish(org.mockito.ArgumentMatchers.any())).thenReturn("event-42");

        TestObservationRegistry registry = TestObservationRegistry.create();
        StreamingSignalServiceImpl service = new StreamingSignalServiceImpl(publisher, registry);

        RecordUserEventRequest request =
                RecordUserEventRequest.newBuilder()
                        .setEvent(
                                UserEventEnvelope.newBuilder()
                                        .setVisitorId("visitor-1")
                                        .setEventType("card_click")
                                        .setSource("browser_sidepanel")
                                        .build())
                        .build();

        List<RecordUserEventResponse> responses = new ArrayList<>();
        StreamObserver<RecordUserEventResponse> observer =
                new StreamObserver<>() {
                    @Override
                    public void onNext(RecordUserEventResponse value) {
                        responses.add(value);
                    }

                    @Override
                    public void onError(Throwable t) {}

                    @Override
                    public void onCompleted() {}
                };

        service.recordUserEvent(request, observer);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).getEventId()).isEqualTo("event-42");
        assertThat(responses.get(0).getStatus()).isEqualTo("accepted");

        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.streaming.record_user_event")
                .that()
                .hasLowCardinalityKeyValue("tp.event_type", "card_click")
                .hasLowCardinalityKeyValue("tp.surface", "browser_sidepanel")
                .hasBeenStopped();
    }

    @Test
    void recordUserEvent_missingFields_tagsUnknown() {
        UserEventPublisher publisher = mock(UserEventPublisher.class);
        when(publisher.publish(org.mockito.ArgumentMatchers.any())).thenReturn("event-0");

        TestObservationRegistry registry = TestObservationRegistry.create();
        StreamingSignalServiceImpl service = new StreamingSignalServiceImpl(publisher, registry);

        service.recordUserEvent(
                RecordUserEventRequest.newBuilder()
                        .setEvent(UserEventEnvelope.getDefaultInstance())
                        .build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(RecordUserEventResponse value) {}

                    @Override
                    public void onError(Throwable t) {}

                    @Override
                    public void onCompleted() {}
                });

        TestObservationRegistryAssert.assertThat(registry)
                .hasObservationWithNameEqualTo("techpulse.streaming.record_user_event")
                .that()
                .hasLowCardinalityKeyValue("tp.event_type", "unknown")
                .hasLowCardinalityKeyValue("tp.surface", "unknown");
    }
}
