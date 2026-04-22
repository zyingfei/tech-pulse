package com.techpulse.streaming.signal.kafka;

import com.fasterxml.jackson.databind.JsonNode;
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
        String eventId = resolveEventId(envelope);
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
                                    envelope.getPayloadJson(),
                                    envelope.getRequestId()));
            kafkaTemplate.send(TOPIC, key, payload);
            return eventId;
        } catch (Exception e) {
            log.error("Failed to publish user event", e);
            throw new RuntimeException("Publish failed", e);
        }
    }

    String resolveEventId(UserEventEnvelope envelope) {
        String clientEventId = extractClientEventId(envelope.getPayloadJson());
        if (!clientEventId.isBlank()) {
            try {
                return UUID.fromString(clientEventId).toString();
            } catch (IllegalArgumentException ignored) {
                log.warn("Ignoring non-UUID browser eventId '{}'", clientEventId);
            }
        }
        return UUID.randomUUID().toString();
    }

    private String extractClientEventId(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return "";
        }
        try {
            JsonNode payload = objectMapper.readTree(payloadJson);
            JsonNode eventId = payload.get("eventId");
            if (eventId != null && eventId.isTextual()) {
                return eventId.asText().trim();
            }
        } catch (Exception e) {
            log.warn("Failed to parse browser payload_json for eventId", e);
        }
        return "";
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
            String payloadJson,
            String requestId) {}
}
