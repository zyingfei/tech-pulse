package com.techpulse.streaming.signal.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class UserEventConsumer {
    private static final Logger log = LoggerFactory.getLogger(UserEventConsumer.class);
    static final String FRESH_KEY_PREFIX = "tp:fresh:";
    static final String SESSION_KEY_PREFIX = "tp:session:";
    static final Duration SESSION_TTL = Duration.ofMinutes(30);

    private final FreshnessStore store;
    private final ObjectMapper objectMapper;

    public UserEventConsumer(FreshnessStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = UserEventPublisher.TOPIC, groupId = "streaming-signal-consumer")
    public void consume(String payload) {
        try {
            UserEventPublisher.EventRecord event =
                    objectMapper.readValue(payload, UserEventPublisher.EventRecord.class);
            double weight = eventWeight(event.eventType());
            if (!event.entityId().isBlank()) {
                // Freshness signal: increment score for tech entity
                store.incrementZScore(FRESH_KEY_PREFIX + "global", event.entityId(), weight);
                // Session profile: track which entities this session interacted with
                if (!event.sessionId().isBlank()) {
                    String sessionKey = SESSION_KEY_PREFIX + event.sessionId();
                    store.incrementHash(sessionKey, event.entityId(), (long) weight);
                    store.expire(sessionKey, SESSION_TTL);
                }
            }
            log.debug("Processed {} event for entity={}", event.eventType(), event.entityId());
        } catch (Exception e) {
            log.error("Failed to process user event: {}", payload, e);
        }
    }

    private double eventWeight(String eventType) {
        return switch (eventType) {
            case "click" -> 2.0;
            case "view" -> 1.0;
            case "search" -> 0.5;
            default -> 1.0;
        };
    }
}
