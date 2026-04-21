package com.techpulse.streaming.signal.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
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
    private final UserEventRepository repository;
    private final MeterRegistry meterRegistry;
    private final ConcurrentMap<String, Counter> eventCounters = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Counter> persistFailureCounters = new ConcurrentHashMap<>();

    public UserEventConsumer(
            FreshnessStore store,
            ObjectMapper objectMapper,
            UserEventRepository repository,
            MeterRegistry meterRegistry) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.repository = repository;
        this.meterRegistry = meterRegistry;
    }

    @KafkaListener(topics = UserEventPublisher.TOPIC, groupId = "streaming-signal-consumer")
    public void consume(String payload) {
        UserEventPublisher.EventRecord event;
        try {
            event = objectMapper.readValue(payload, UserEventPublisher.EventRecord.class);
        } catch (Exception e) {
            log.error("Failed to parse user event: {}", payload, e);
            return;
        }

        // Freshness + session counters (Redis) — ranking-path signals.
        try {
            double weight = eventWeight(event.eventType());
            if (!event.entityId().isBlank()) {
                store.incrementZScore(FRESH_KEY_PREFIX + "global", event.entityId(), weight);
                if (!event.sessionId().isBlank()) {
                    String sessionKey = SESSION_KEY_PREFIX + event.sessionId();
                    store.incrementHash(sessionKey, event.entityId(), (long) weight);
                    store.expire(sessionKey, SESSION_TTL);
                }
            }
        } catch (Exception e) {
            log.warn("Freshness/session update failed for event: {}", payload, e);
        }

        // Durable user_event row — dashboards + offline analysis.
        try {
            repository.insert(event);
        } catch (Exception e) {
            persistFailureCounter(event.eventType()).increment();
            // Pass the throwable so the stack lands in the log for alpha
            // debugging; the repository already logs the summary separately.
            log.warn("user_event persist failed for event_type={}", event.eventType(), e);
        }

        eventCounter(event.eventType()).increment();
        log.debug("Processed {} event for entity={}", event.eventType(), event.entityId());
    }

    private Counter eventCounter(String eventType) {
        String key = eventType == null || eventType.isBlank() ? "unknown" : eventType;
        return eventCounters.computeIfAbsent(
                key,
                t ->
                        Counter.builder("techpulse.user_events")
                                .description("User analytics events consumed from Kafka")
                                .tags(List.of(Tag.of("event_type", t)))
                                .register(meterRegistry));
    }

    private Counter persistFailureCounter(String eventType) {
        String key = eventType == null || eventType.isBlank() ? "unknown" : eventType;
        return persistFailureCounters.computeIfAbsent(
                key,
                t ->
                        Counter.builder("techpulse.user_events.persist_failures")
                                .description("user_event DB insert failures")
                                .tags(List.of(Tag.of("event_type", t)))
                                .register(meterRegistry));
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
