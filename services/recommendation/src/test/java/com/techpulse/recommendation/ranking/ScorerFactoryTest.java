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
                        surface_scope TEXT,
                        model_family TEXT,
                        slot TEXT,
                        runtime TEXT,
                        feature_schema_hash TEXT,
                        feature_snapshot_ver TEXT,
                        training_run_id TEXT,
                        alias TEXT,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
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

    @Test
    void resolveSlot_returnsActiveScopedRow() {
        jdbcTemplate.update(
                """
                INSERT INTO model_registry_entry (
                    model_id, version, artifact_url, status,
                    surface_scope, model_family, slot, runtime, feature_schema_hash
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                "baseline-linear-browser-v1",
                "1",
                "linear:baseline",
                "active",
                "browser_sidepanel",
                "browser_ranker",
                "active",
                "linear",
                "schema-v1");

        var resolved = factory.resolveSlot("browser_sidepanel", "browser_ranker", "active");

        assertThat(resolved).isPresent();
        assertThat(resolved.orElseThrow().modelId()).isEqualTo("baseline-linear-browser-v1");
        assertThat(resolved.orElseThrow().modelVersion()).isEqualTo("1");
        assertThat(resolved.orElseThrow().runtime()).isEqualTo("linear");
        assertThat(resolved.orElseThrow().featureSchemaHash()).isEqualTo("schema-v1");
        assertThat(resolved.orElseThrow().scorer()).isSameAs(linearScorer);
    }

    @Test
    void resolveSlot_returnsEmptyWhenNoScopedRowExists() {
        assertThat(factory.resolveSlot("browser_sidepanel", "browser_ranker", "active")).isEmpty();
    }

    @Test
    void resolveSlot_distinguishesActiveAndShadowSlots() {
        jdbcTemplate.update(
                """
                INSERT INTO model_registry_entry (
                    model_id, version, artifact_url, status,
                    surface_scope, model_family, slot, runtime
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                "baseline-linear-browser-v1",
                "1",
                "linear:baseline",
                "active",
                "browser_sidepanel",
                "browser_ranker",
                "active",
                "linear");
        jdbcTemplate.update(
                """
                INSERT INTO model_registry_entry (
                    model_id, version, artifact_url, status,
                    surface_scope, model_family, slot, runtime
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                "challenger-browser-v2",
                "2",
                "linear:baseline",
                "shadow",
                "browser_sidepanel",
                "browser_ranker",
                "shadow",
                "linear");

        var active = factory.resolveSlot("browser_sidepanel", "browser_ranker", "active");
        var shadow = factory.resolveSlot("browser_sidepanel", "browser_ranker", "shadow");

        assertThat(active).isPresent();
        assertThat(shadow).isPresent();
        assertThat(active.orElseThrow().modelId()).isEqualTo("baseline-linear-browser-v1");
        assertThat(shadow.orElseThrow().modelId()).isEqualTo("challenger-browser-v2");
    }
}
