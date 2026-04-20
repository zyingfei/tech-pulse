package com.techpulse.streaming.signal.kafka;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UserEventConsumerTest {

    @Mock private FreshnessStore store;

    private UserEventConsumer consumer;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        consumer = new UserEventConsumer(store, objectMapper);
    }

    @Test
    void clickEventIncrementsFreshnessScore() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                "visitor-1",
                                "session-abc",
                                "click",
                                "entity-kotlin",
                                "",
                                0,
                                "2026-04-19T10:00:00Z"));

        consumer.consume(payload);

        verify(store).incrementZScore("tp:fresh:global", "entity-kotlin", 2.0);
        verify(store).incrementHash("tp:session:session-abc", "entity-kotlin", 2L);
        verify(store).expire("tp:session:session-abc", Duration.ofMinutes(30));
    }

    @Test
    void sessionKeyGetsTtlSet() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                "visitor-2",
                                "session-xyz",
                                "view",
                                "entity-rust",
                                "",
                                1,
                                "2026-04-19T10:01:00Z"));

        consumer.consume(payload);

        verify(store).incrementZScore("tp:fresh:global", "entity-rust", 1.0);
        verify(store).expire(eq("tp:session:session-xyz"), eq(Duration.ofMinutes(30)));
    }

    @Test
    void blankEntityIdIsSkipped() throws Exception {
        String payload =
                objectMapper.writeValueAsString(
                        new UserEventPublisher.EventRecord(
                                "visitor-3",
                                "session-noe",
                                "search",
                                "",
                                "kotlin frameworks",
                                0,
                                "2026-04-19T10:02:00Z"));

        consumer.consume(payload);

        verifyNoInteractions(store);
    }
}
