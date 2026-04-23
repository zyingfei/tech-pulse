package com.techpulse.recommendation.shadow;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.proto.recommendation.Recommendation;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Map;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ShadowObservationRecorderTest {

    private JdbcTemplate jdbcTemplate;
    private ShadowObservationRecorder recorder;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:shadow_observation_test_"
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
                        surface_scope TEXT NOT NULL,
                        model_family TEXT NOT NULL,
                        active_model_id TEXT NOT NULL,
                        shadow_model_id TEXT,
                        policy_version TEXT,
                        feature_set_version TEXT,
                        feature_schema_hash TEXT,
                        candidate_set_hash TEXT,
                        active_ranked_ids_json TEXT,
                        shadow_ranked_ids_json TEXT,
                        active_scores_json TEXT,
                        shadow_scores_json TEXT,
                        active_latency_ms INTEGER,
                        shadow_latency_ms INTEGER,
                        clicked_entity_id TEXT,
                        click_rank_active INTEGER,
                        click_rank_shadow INTEGER,
                        error_json TEXT
                    )
                    """);
        }

        jdbcTemplate = new JdbcTemplate(ds);
        recorder = new JdbcShadowObservationRecorder(jdbcTemplate, new ObjectMapper());
    }

    @Test
    void record_writesObservationRow() {
        recorder.record(
                new ShadowObservationRecorder.Observation(
                        "req-1",
                        "browser_sidepanel",
                        "browser_ranker",
                        "active-v1",
                        "shadow-v2",
                        "policy-v1",
                        "features-v1",
                        "schema-v1",
                        "candidate-hash",
                        java.util.List.of(
                                Recommendation.newBuilder()
                                        .setEntityId("redis")
                                        .setScore(0.9f)
                                        .setRank(1)
                                        .build()),
                        java.util.List.of(
                                Recommendation.newBuilder()
                                        .setEntityId("postgresql")
                                        .setScore(0.8f)
                                        .setRank(1)
                                        .build()),
                        12,
                        18));

        Map<String, Object> row =
                jdbcTemplate.queryForMap(
                        "SELECT * FROM shadow_eval_observation WHERE request_id = ?", "req-1");

        assertThat(row.get("surface_scope")).isEqualTo("browser_sidepanel");
        assertThat(row.get("model_family")).isEqualTo("browser_ranker");
        assertThat(row.get("active_model_id")).isEqualTo("active-v1");
        assertThat(row.get("shadow_model_id")).isEqualTo("shadow-v2");
        assertThat(row.get("policy_version")).isEqualTo("policy-v1");
        assertThat(row.get("feature_set_version")).isEqualTo("features-v1");
        assertThat(row.get("feature_schema_hash")).isEqualTo("schema-v1");
        assertThat(row.get("candidate_set_hash")).isEqualTo("candidate-hash");
        assertThat((String) row.get("active_ranked_ids_json")).contains("redis");
        assertThat((String) row.get("shadow_ranked_ids_json")).contains("postgresql");
        assertThat((String) row.get("active_scores_json")).contains("0.9");
        assertThat((String) row.get("shadow_scores_json")).contains("0.8");
        assertThat(row.get("active_latency_ms")).isEqualTo(12);
        assertThat(row.get("shadow_latency_ms")).isEqualTo(18);
        assertThat(row.get("error_json")).isNull();
    }

    @Test
    void recordFailure_writesOnlyErrorPayload() {
        recorder.recordFailure(
                new ShadowObservationRecorder.FailureObservation(
                        "req-2",
                        "browser_sidepanel",
                        "browser_ranker",
                        "active-v1",
                        "shadow-v2",
                        "policy-v1",
                        "features-v1",
                        "schema-v1",
                        "candidate-hash",
                        Map.of("type", "shadow_error", "message", "boom")));

        Map<String, Object> row =
                jdbcTemplate.queryForMap(
                        "SELECT * FROM shadow_eval_observation WHERE request_id = ?", "req-2");

        assertThat((String) row.get("error_json")).contains("shadow_error");
        assertThat(row.get("active_ranked_ids_json")).isNull();
        assertThat(row.get("shadow_ranked_ids_json")).isNull();
        assertThat(row.get("active_scores_json")).isNull();
        assertThat(row.get("shadow_scores_json")).isNull();
    }
}
