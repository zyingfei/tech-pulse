package com.techpulse.streaming.signal.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.proto.streaming.UserEventEnvelope;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserEventPublisherTest {

    private ObjectMapper objectMapper;
    private UserEventPublisher publisher;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        publisher = new UserEventPublisher(null, objectMapper);
    }

    @Test
    void resolveEventIdReusesClientEventIdFromPayloadJson() throws Exception {
        String clientEventId = "550e8400-e29b-41d4-a716-446655440000";
        UserEventEnvelope envelope =
                UserEventEnvelope.newBuilder()
                        .setVisitorId("visitor-1")
                        .setSessionId("session-1")
                        .setEventType("entity_click")
                        .setEntityId("postgres")
                        .setOccurredAt("2026-04-22T19:30:00Z")
                        .setSchemaVersion("browser-v1")
                        .setSource("extension")
                        .setPayloadJson(objectMapper.writeValueAsString(Map.of("eventId", clientEventId)))
                        .build();

        assertThat(publisher.resolveEventId(envelope)).isEqualTo(clientEventId);
    }
}
