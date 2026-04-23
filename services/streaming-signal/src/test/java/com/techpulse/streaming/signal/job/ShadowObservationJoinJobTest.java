package com.techpulse.streaming.signal.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ShadowObservationJoinJobTest {

    private JdbcTemplate jdbcTemplate;
    private SimpleMeterRegistry meterRegistry;
    private ShadowObservationJoinJob job;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:shadow_join_test_"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
                    CREATE TABLE shadow_eval_observation (
                        observation_id BIGSERIAL PRIMARY KEY,
                        request_id TEXT NOT NULL,
                        active_ranked_ids_json TEXT,
                        shadow_ranked_ids_json TEXT,
                        clicked_entity_id TEXT,
                        click_rank_active INTEGER,
                        click_rank_shadow INTEGER
                    )
                    """);
            stmt.execute(
                    """
                    CREATE TABLE user_event (
                        event_id UUID PRIMARY KEY,
                        event_type TEXT NOT NULL,
                        entity_id TEXT,
                        request_id TEXT,
                        occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        received_at TIMESTAMP WITH TIME ZONE NOT NULL
                    )
                    """);
        }

        jdbcTemplate = new JdbcTemplate(ds);
        meterRegistry = new SimpleMeterRegistry();
        job = new ShadowObservationJoinJob(jdbcTemplate, new ObjectMapper(), meterRegistry);
    }

    @Test
    void runOnce_backfillsRanksTracksMissesAndIsIdempotent() {
        insertObservation("req-1", "[\"redis\",\"java\",\"go\"]", "[\"java\",\"redis\",\"go\"]");
        insertObservation("req-2", "[\"kotlin\",\"rust\"]", "[\"rust\",\"kotlin\"]");

        insertUserEvent(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                "card_click",
                "redis",
                "req-1",
                "2026-04-22T10:00:00Z");
        insertUserEvent(
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                "search_link_click",
                "rust",
                "req-2",
                "2026-04-22T10:01:00Z");
        insertUserEvent(
                UUID.fromString("33333333-3333-3333-3333-333333333333"),
                "bridge_suggestion_click",
                "missing",
                "req-missing",
                "2026-04-22T10:02:00Z");

        job.runOnce();

        Map<String, Object> req1 =
                jdbcTemplate.queryForMap(
                        "SELECT clicked_entity_id, click_rank_active, click_rank_shadow"
                                + " FROM shadow_eval_observation WHERE request_id = ?",
                        "req-1");
        Map<String, Object> req2 =
                jdbcTemplate.queryForMap(
                        "SELECT clicked_entity_id, click_rank_active, click_rank_shadow"
                                + " FROM shadow_eval_observation WHERE request_id = ?",
                        "req-2");

        assertThat(req1.get("clicked_entity_id")).isEqualTo("redis");
        assertThat(req1.get("click_rank_active")).isEqualTo(1);
        assertThat(req1.get("click_rank_shadow")).isEqualTo(2);
        assertThat(req2.get("clicked_entity_id")).isEqualTo("rust");
        assertThat(req2.get("click_rank_active")).isEqualTo(2);
        assertThat(req2.get("click_rank_shadow")).isEqualTo(1);
        assertThat(meterRegistry.counter("techpulse.shadow.join.rows_joined").count())
                .isEqualTo(2.0);
        assertThat(
                        meterRegistry
                                .counter("techpulse.shadow.join.events_without_observation")
                                .count())
                .isEqualTo(1.0);
        assertThat(
                        meterRegistry
                                .find("techpulse.shadow.join.last_success_timestamp")
                                .gauge()
                                .value())
                .isGreaterThan(0.0);

        double rowsJoinedAfterFirstRun =
                meterRegistry.counter("techpulse.shadow.join.rows_joined").count();

        job.runOnce();

        Map<String, Object> req1AfterSecondRun =
                jdbcTemplate.queryForMap(
                        "SELECT clicked_entity_id, click_rank_active, click_rank_shadow"
                                + " FROM shadow_eval_observation WHERE request_id = ?",
                        "req-1");
        assertThat(req1AfterSecondRun).isEqualTo(req1);
        assertThat(meterRegistry.counter("techpulse.shadow.join.rows_joined").count())
                .isEqualTo(rowsJoinedAfterFirstRun);
    }

    private void insertObservation(
            String requestId, String activeRankedIdsJson, String shadowRankedIdsJson) {
        jdbcTemplate.update(
                """
                INSERT INTO shadow_eval_observation (
                    request_id,
                    active_ranked_ids_json,
                    shadow_ranked_ids_json
                )
                VALUES (?, ?, ?)
                """,
                requestId,
                activeRankedIdsJson,
                shadowRankedIdsJson);
    }

    private void insertUserEvent(
            UUID eventId, String eventType, String entityId, String requestId, String occurredAt) {
        OffsetDateTime timestamp = OffsetDateTime.parse(occurredAt);
        jdbcTemplate.update(
                """
                INSERT INTO user_event (
                    event_id,
                    event_type,
                    entity_id,
                    request_id,
                    occurred_at,
                    received_at
                )
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                eventId,
                eventType,
                entityId,
                requestId,
                timestamp,
                timestamp);
    }
}
