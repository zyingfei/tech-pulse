package com.techpulse.streaming.signal.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.proto.streaming.UserEventEnvelope;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
public class UserEventPublisher {
    static final String TOPIC = "user-events";
    private static final Logger log = LoggerFactory.getLogger(UserEventPublisher.class);
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public UserEventPublisher(
            KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    public String publish(UserEventEnvelope envelope) {
        // Allocate the event_id HERE so it is the same identifier returned to
        // the GraphQL client AND persisted by the consumer in the user_event
        // table. Previously the client saw "${visitor}-${millis}" while the
        // consumer generated its own UUID — the two never correlated.
        String eventId = UUID.randomUUID().toString();
        try {
            String key =
                    envelope.getSessionId().isBlank()
                            ? envelope.getVisitorId()
                            : envelope.getSessionId();
            String payload =
                    objectMapper.writeValueAsString(
                            new EventRecord(
                                    eventId,
                                    envelope.getVisitorId(),
                                    envelope.getSessionId(),
                                    envelope.getEventType(),
                                    envelope.getEntityId(),
                                    envelope.getQuery(),
                                    envelope.getPosition(),
                                    envelope.getSource(),
                                    envelope.getOccurredAt(),
                                    envelope.getSchemaVersion(),
                                    envelope.getPayloadJson()));
            kafkaTemplate.send(TOPIC, key, payload);
            return eventId;
        } catch (Exception e) {
            log.error("Failed to publish user event", e);
            throw new RuntimeException("Publish failed", e);
        }
    }

    public record EventRecord(
            String eventId,
            String visitorId,
            String sessionId,
            String eventType,
            String entityId,
            String query,
            int position,
            String source,
            String occurredAt,
            String schemaVersion,
            String payloadJson) {}
}
