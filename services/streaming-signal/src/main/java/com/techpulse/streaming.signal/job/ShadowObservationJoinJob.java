package com.techpulse.streaming.signal.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ShadowObservationJoinJob {
    private static final Logger log = LoggerFactory.getLogger(ShadowObservationJoinJob.class);
    private static final String CLICK_EVENT_TYPES_SQL =
            """
            ('card_click','bridge_suggestion_click','memory_recall_click','search_link_click')
            """;
    private static final String FIND_PENDING_JOINS_SQL =
            """
            SELECT request_id, entity_id, active_ranked_ids_json, shadow_ranked_ids_json
              FROM (
                    SELECT o.request_id,
                           ue.entity_id,
                           o.active_ranked_ids_json,
                           o.shadow_ranked_ids_json,
                           ROW_NUMBER() OVER (
                               PARTITION BY o.request_id
                               ORDER BY ue.occurred_at DESC,
                                        ue.received_at DESC,
                                        CAST(ue.event_id AS VARCHAR) DESC
                           ) AS rn
                      FROM shadow_eval_observation o
                      JOIN user_event ue
                        ON ue.request_id = o.request_id
                     WHERE o.clicked_entity_id IS NULL
                       AND ue.request_id IS NOT NULL
                       AND TRIM(ue.request_id) <> ''
                       AND ue.event_type IN
            """ + CLICK_EVENT_TYPES_SQL
                    + """
                       AND ue.entity_id IS NOT NULL
                       AND TRIM(ue.entity_id) <> ''
                   ) joined
             WHERE rn = 1
            """;
    private static final String UPDATE_JOIN_SQL =
            """
            UPDATE shadow_eval_observation
               SET clicked_entity_id = ?,
                   click_rank_active = ?,
                   click_rank_shadow = ?
             WHERE request_id = ?
               AND clicked_entity_id IS NULL
            """;
    private static final String EVENTS_WITHOUT_OBSERVATION_SQL =
            """
            SELECT COUNT(*)
              FROM user_event ue
             WHERE ue.request_id IS NOT NULL
               AND TRIM(ue.request_id) <> ''
               AND ue.event_type IN
            """ + CLICK_EVENT_TYPES_SQL
                    + """
               AND NOT EXISTS (
                   SELECT 1
                     FROM shadow_eval_observation o
                    WHERE o.request_id = ue.request_id
               )
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Counter rowsJoinedCounter;
    private final Counter eventsWithoutObservationCounter;
    private final AtomicLong lastSuccessEpochSeconds = new AtomicLong(0);

    public ShadowObservationJoinJob(
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.rowsJoinedCounter =
                Counter.builder("techpulse.shadow.join.rows_joined")
                        .description("shadow_eval_observation rows backfilled from click events")
                        .register(meterRegistry);
        this.eventsWithoutObservationCounter =
                Counter.builder("techpulse.shadow.join.events_without_observation")
                        .description(
                                "Click-like user_event rows with request_id but no matching shadow observation")
                        .register(meterRegistry);
        Gauge.builder(
                        "techpulse.shadow.join.last_success_timestamp",
                        lastSuccessEpochSeconds,
                        AtomicLong::doubleValue)
                .description("Epoch seconds of the last successful shadow observation join run")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${techpulse.streaming.shadow-join.fixed-delay-ms:60000}")
    public void runScheduled() {
        runOnce();
    }

    void runOnce() {
        List<PendingJoin> pendingJoins =
                jdbcTemplate.query(
                        FIND_PENDING_JOINS_SQL,
                        (rs, rowNum) ->
                                new PendingJoin(
                                        rs.getString("request_id"),
                                        rs.getString("entity_id"),
                                        rs.getString("active_ranked_ids_json"),
                                        rs.getString("shadow_ranked_ids_json")));

        int rowsJoined = updatePendingRows(pendingJoins);
        if (rowsJoined > 0) {
            rowsJoinedCounter.increment(rowsJoined);
        }

        long eventsWithoutObservation =
                jdbcTemplate.queryForObject(EVENTS_WITHOUT_OBSERVATION_SQL, Long.class);
        if (eventsWithoutObservation > 0) {
            eventsWithoutObservationCounter.increment(eventsWithoutObservation);
        }

        long now = Instant.now().getEpochSecond();
        lastSuccessEpochSeconds.set(now);
        log.debug(
                "[shadow-join] completed rows_joined={} events_without_observation={}",
                rowsJoined,
                eventsWithoutObservation);
    }

    private int updatePendingRows(List<PendingJoin> pendingJoins) {
        if (pendingJoins.isEmpty()) {
            return 0;
        }

        int[] updates =
                jdbcTemplate.batchUpdate(
                        UPDATE_JOIN_SQL,
                        new BatchPreparedStatementSetter() {
                            @Override
                            public void setValues(PreparedStatement ps, int i) throws SQLException {
                                PendingJoin join = pendingJoins.get(i);
                                ps.setString(1, join.entityId());
                                setNullableInteger(
                                        ps,
                                        2,
                                        findRank(
                                                join.activeRankedIdsJson(),
                                                join.entityId(),
                                                join.requestId(),
                                                "active_ranked_ids_json"));
                                setNullableInteger(
                                        ps,
                                        3,
                                        findRank(
                                                join.shadowRankedIdsJson(),
                                                join.entityId(),
                                                join.requestId(),
                                                "shadow_ranked_ids_json"));
                                ps.setString(4, join.requestId());
                            }

                            @Override
                            public int getBatchSize() {
                                return pendingJoins.size();
                            }
                        });
        return Arrays.stream(updates).filter(count -> count > 0).sum();
    }

    private void setNullableInteger(PreparedStatement ps, int parameterIndex, Integer value)
            throws SQLException {
        if (value == null) {
            ps.setNull(parameterIndex, java.sql.Types.INTEGER);
            return;
        }
        ps.setInt(parameterIndex, value);
    }

    private Integer findRank(String rankedIdsJson, String entityId, String requestId, String column) {
        if (rankedIdsJson == null || rankedIdsJson.isBlank()) {
            return null;
        }
        try {
            JsonNode rankedIds = objectMapper.readTree(rankedIdsJson);
            if (!rankedIds.isArray()) {
                log.warn(
                        "[shadow-join] request_id={} column={} is not a JSON array",
                        requestId,
                        column);
                return null;
            }
            for (int i = 0; i < rankedIds.size(); i++) {
                if (entityId.equals(rankedIds.get(i).asText())) {
                    return i + 1;
                }
            }
            return null;
        } catch (Exception e) {
            log.warn(
                    "[shadow-join] failed to parse {} for request_id={}",
                    column,
                    requestId,
                    e);
            return null;
        }
    }

    private record PendingJoin(
            String requestId,
            String entityId,
            String activeRankedIdsJson,
            String shadowRankedIdsJson) {}
}
