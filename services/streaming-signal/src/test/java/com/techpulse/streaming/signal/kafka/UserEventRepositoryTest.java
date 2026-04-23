package com.techpulse.streaming.signal.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@ExtendWith(MockitoExtension.class)
class UserEventRepositoryTest {

    @Mock private NamedParameterJdbcTemplate jdbc;

    @Captor private ArgumentCaptor<MapSqlParameterSource> paramsCaptor;

    @Test
    void insertBindsRequestIdWhenPresent() {
        UserEventRepository repository = new UserEventRepository(jdbc);
        UserEventPublisher.EventRecord event =
                new UserEventPublisher.EventRecord(
                        UUID.randomUUID().toString(),
                        "visitor-1",
                        "session-1",
                        "click",
                        "entity-kotlin",
                        "",
                        1,
                        "live",
                        "2026-04-19T10:00:00Z",
                        "v1",
                        "{}",
                        "abc-123");

        repository.insert(event);

        verify(jdbc).update(any(String.class), paramsCaptor.capture());
        Map<String, Object> values = paramsCaptor.getValue().getValues();
        assertThat(values.get("request_id")).isEqualTo("abc-123");
    }

    @Test
    void insertStoresNullRequestIdWhenBlank() {
        UserEventRepository repository = new UserEventRepository(jdbc);
        UserEventPublisher.EventRecord event =
                new UserEventPublisher.EventRecord(
                        UUID.randomUUID().toString(),
                        "visitor-2",
                        "session-2",
                        "view",
                        "entity-rust",
                        "",
                        1,
                        "live",
                        "2026-04-19T10:01:00Z",
                        "v1",
                        "{}",
                        "");

        repository.insert(event);

        verify(jdbc).update(any(String.class), paramsCaptor.capture());
        Map<String, Object> values = paramsCaptor.getValue().getValues();
        assertThat(values).containsEntry("request_id", null);
    }
}
