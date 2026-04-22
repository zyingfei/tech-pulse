package com.techpulse.streaming.signal.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UserEventConsumerTest {

    @Mock private FreshnessStore store;
    @Mock private UserEventRepository repository;

    private UserEventConsumer consumer;
    private ObjectMapper objectMapper;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        meterRegistry = new SimpleMeterRegistry();
        Mockito.lenient().when(repository.insert(any())).thenReturn(UUID.randomUUID());
        consumer = new UserEventConsumer(store, objectMapper, repository, meterRegistry);
    }

    @Test
    void clickEventIncrementsFreshnessScoreAndPersists() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                UUID.randomUUID().toString(),
                                "visitor-1",
                                "session-abc",
                                "click",
                                "entity-kotlin",
                                "",
                                0,
                                "live",
                                "2026-04-19T10:00:00Z",
                                "v1",
                                "{}",
                                null));

        consumer.consume(payload);

        verify(store).incrementZScore("tp:fresh:global", "entity-kotlin", 2.0);
        verify(store).incrementHash("tp:session:session-abc", "entity-kotlin", 2L);
        verify(store).expire("tp:session:session-abc", Duration.ofMinutes(30));
        verify(repository).insert(any());
        assertThat(meterRegistry.counter("techpulse.user_events", "event_type", "click").count())
                .isEqualTo(1.0);
    }

    @Test
    void sessionKeyGetsTtlSet() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                UUID.randomUUID().toString(),
                                "visitor-2",
                                "session-xyz",
                                "view",
                                "entity-rust",
                                "",
                                1,
                                "live",
                                "2026-04-19T10:01:00Z",
                                "v1",
                                null,
                                null));

        consumer.consume(payload);

        verify(store).incrementZScore("tp:fresh:global", "entity-rust", 1.0);
        verify(store).expire(eq("tp:session:session-xyz"), eq(Duration.ofMinutes(30)));
        verify(repository).insert(any());
    }

    @Test
    void blankEntityIdSkipsFreshnessButStillPersists() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                UUID.randomUUID().toString(),
                                "visitor-3",
                                "session-noe",
                                "search",
                                "",
                                "kotlin frameworks",
                                0,
                                "live",
                                "2026-04-19T10:02:00Z",
                                "v1",
                                null,
                                null));

        consumer.consume(payload);

        verifyNoInteractions(store);
        verify(repository).insert(any());
        assertThat(meterRegistry.counter("techpulse.user_events", "event_type", "search").count())
                .isEqualTo(1.0);
    }

    @Test
    void requestIdIsForwardedToRepositoryInsert() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                UUID.randomUUID().toString(),
                                "visitor-4",
                                "session-req",
                                "click",
                                "entity-java",
                                "",
                                0,
                                "live",
                                "2026-04-19T10:03:00Z",
                                "v1",
                                null,
                                "abc-123"));

        consumer.consume(payload);

        verify(repository)
                .insert(argThat(event -> "abc-123".equals(event.requestId())));
    }

    @Test
    void emptyRequestIdIsForwardedAsEmptyStringForNullPersistence() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                UUID.randomUUID().toString(),
                                "visitor-5",
                                "session-null",
                                "view",
                                "entity-go",
                                "",
                                0,
                                "live",
                                "2026-04-19T10:04:00Z",
                                "v1",
                                null,
                                ""));

        consumer.consume(payload);

        verify(repository).insert(argThat(event -> event.requestId() != null && event.requestId().isEmpty()));
    }
}
