package com.techpulse.recommendation.ranking;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.Statement;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Tests for ScorerFactory.
 *
 * <p>Verifies the resolution logic: null/builtin refs → LinearScorer, unknown model refs → fallback
 * to LinearScorer (with warning). Full ONNX loading is tested at the integration level.
 */
class ScorerFactoryTest {

    private ScorerFactory factory;
    private LinearScorer linearScorer;
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:scorer_test_"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
                    CREATE TABLE model_registry_entry (
                        model_id TEXT PRIMARY KEY,
                        version TEXT,
                        artifact_url TEXT,
                        metrics TEXT,
                        status TEXT DEFAULT 'shadow',
                        feature_snapshot_ver TEXT,
                        training_run_id TEXT,
                        alias TEXT
                    )
                    """);
        }

        jdbcTemplate = new JdbcTemplate(ds);
        linearScorer = new LinearScorer();
        factory = new ScorerFactory(linearScorer, jdbcTemplate, new ObjectMapper());
    }

    @Test
    void nullModelRef_returnsLinearScorer() {
        Scorer scorer = factory.resolveScorer(null);
        assertThat(scorer).isSameAs(linearScorer);
    }

    @Test
    void builtinModelRef_returnsLinearScorer() {
        Scorer scorer = factory.resolveScorer("builtin://linear-v1");
        assertThat(scorer).isSameAs(linearScorer);
    }

    @Test
    void unknownModelRef_fallsBackToLinearScorer() {
        // No model_registry_entry row for this model_id → should fall back
        Scorer scorer = factory.resolveScorer("nonexistent-model");
        assertThat(scorer).isSameAs(linearScorer);
    }

    @Test
    void modelWithFailedStatus_fallsBackToLinearScorer() {
        // Register a model with status='failed' — should not be loaded
        jdbcTemplate.update(
                "INSERT INTO model_registry_entry (model_id, version, artifact_url, status) VALUES (?, ?, ?, ?)",
                "failed-model",
                "v1",
                "file:///nonexistent/path.onnx",
                "failed");

        Scorer scorer = factory.resolveScorer("failed-model");
        assertThat(scorer).isSameAs(linearScorer);
    }

    @Test
    void modelWithMissingArtifact_fallsBackToLinearScorer() {
        // Register a model pointing to a nonexistent file
        jdbcTemplate.update(
                "INSERT INTO model_registry_entry (model_id, version, artifact_url, status) VALUES (?, ?, ?, ?)",
                "missing-artifact",
                "v1",
                "file:///tmp/nonexistent_model_" + System.nanoTime() + ".onnx",
                "shadow");

        Scorer scorer = factory.resolveScorer("missing-artifact");
        assertThat(scorer).isSameAs(linearScorer);
    }

    @Test
    void resolveScorer_isIdempotent() {
        // Multiple calls with null should return the same LinearScorer
        Scorer first = factory.resolveScorer(null);
        Scorer second = factory.resolveScorer(null);
        assertThat(first).isSameAs(second);
    }
}
