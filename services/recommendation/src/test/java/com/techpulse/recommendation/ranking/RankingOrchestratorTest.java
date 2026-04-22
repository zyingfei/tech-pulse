package com.techpulse.recommendation.ranking;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.proto.recommendation.Recommendation;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class RankingOrchestratorTest {

    private JdbcDataSource dataSource;
    private RankingOrchestrator ranker;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL(
                "jdbc:h2:mem:ranker_test_"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        initSchema(dataSource);
        seedPolicyAndFeatures(dataSource);

        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        NamedParameterJdbcTemplate namedJdbc = new NamedParameterJdbcTemplate(dataSource);
        RankingPolicyQueryService policyService =
                new RankingPolicyQueryService(jdbcTemplate, new ObjectMapper());
        TechFeatureQueryService featureService = new TechFeatureQueryService(namedJdbc);
        LinearScorer scorer = new LinearScorer();
        ScorerFactory scorerFactory = new ScorerFactory(scorer, jdbcTemplate, new ObjectMapper());
        ranker = new RankingOrchestrator(policyService, featureService, scorerFactory);
    }

    private static void initSchema(DataSource ds) throws Exception {
        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
          CREATE TABLE ranking_policy (
              version TEXT PRIMARY KEY,
              feature_set_version TEXT,
              weights TEXT NOT NULL,
              is_active BOOLEAN DEFAULT FALSE,
              surface TEXT,
              model_ref TEXT,
              created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
          """);
            stmt.execute(
                    """
          CREATE TABLE active_feature_snapshot (
              surface TEXT PRIMARY KEY,
              snapshot_ver TEXT NOT NULL,
              feature_set_version TEXT NOT NULL,
              activated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              activated_by TEXT,
              evaluation_report_id TEXT)
          """);
            stmt.execute(
                    """
          CREATE TABLE technology (
              id TEXT PRIMARY KEY,
              quality_score FLOAT DEFAULT 0.0,
              suppressed_at TIMESTAMP WITH TIME ZONE NULL)
          """);
            stmt.execute(
                    """
          CREATE TABLE trend_summary (
              tech_id TEXT PRIMARY KEY,
              growth_score FLOAT DEFAULT 0.0,
              momentum_score FLOAT DEFAULT 0.0,
              breakout_score FLOAT DEFAULT 0.0)
          """);
            stmt.execute(
                    """
          CREATE TABLE tech_graph_feature (
              tech_id TEXT NOT NULL,
              feature_snapshot_ver TEXT NOT NULL,
              feature_set_version TEXT NOT NULL,
              pagerank FLOAT NOT NULL DEFAULT 0.0,
              bridge_score FLOAT NOT NULL DEFAULT 0.0,
              community_size INT NOT NULL DEFAULT 0,
              computed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              PRIMARY KEY (tech_id, feature_snapshot_ver))
          """);
            stmt.execute(
                    """
          CREATE TABLE feature_snapshot (
              version TEXT PRIMARY KEY,
              feature_set_version TEXT,
              snapshot_url TEXT,
              created_by TEXT,
              created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
          """);
            stmt.execute(
                    """
          CREATE TABLE entity_feature (
              tech_id TEXT NOT NULL,
              snapshot_ver TEXT NOT NULL,
              feature_set_version TEXT NOT NULL,
              feature_name TEXT NOT NULL,
              source_key TEXT NOT NULL,
              "value" DOUBLE PRECISION NOT NULL DEFAULT 0.0,
              confidence DOUBLE PRECISION NOT NULL DEFAULT 1.0,
              computed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              PRIMARY KEY (tech_id, snapshot_ver, feature_set_version, feature_name, source_key))
          """);
        }
    }

    private static void seedPolicyAndFeatures(DataSource ds) throws Exception {
        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
          INSERT INTO ranking_policy (version, feature_set_version, weights, is_active)
          VALUES ('test-policy-v1', 'v1',
              '{"growth_score": 0.5, "breakout_score": 0.5, "freshness_score": 0.0,
                "momentum_score": 0.0, "pagerank": 0.0, "bridge_score": 0.0,
                "community_size": 0.0, "semantic_similarity": 0.0}',
              TRUE)
          """);
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('entity-a', 0.5)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('entity-b', 0.3)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('low-breakout', 0.1)");
            stmt.execute(
                    "INSERT INTO technology (id, quality_score) VALUES ('high-breakout', 0.9)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('entity-x', 0.8)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('entity-z', 0.5)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('a', 0.9)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('b', 0.7)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('c', 0.5)");

            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('entity-a', 0.9, 0.1, 0.1)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('entity-b', 0.2, 0.1, 0.8)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('low-breakout', 0.1, 0.1, 0.1)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('high-breakout', 0.2, 0.1, 0.9)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('entity-x', 0.8, 0.5, 0.3)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('entity-z', 0.2, 0.3, 0.9)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('a', 0.9, 0.8, 0.7)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('b', 0.7, 0.6, 0.5)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES ('c', 0.5, 0.4, 0.3)");
        }
    }

    @Test
    void ranksEntitiesByWeightedScoreDescending() {
        // entity-a: growth 0.9*0.5 + breakout 0.1*0.5 = 0.50
        // entity-b: growth 0.2*0.5 + breakout 0.8*0.5 = 0.50
        RankingOrchestrator.RankResult result =
                ranker.rank(List.of("entity-a", "entity-b"), 10, false, "");

        assertThat(result.recommendations()).hasSize(2);
        assertThat(result.recommendations().get(0).getRank()).isEqualTo(1);
        assertThat(result.recommendations().get(1).getRank()).isEqualTo(2);
        assertThat(result.recommendations().get(0).getScore())
                .isGreaterThanOrEqualTo(result.recommendations().get(1).getScore());
    }

    @Test
    void highBreakoutEntityRanksFirst() {
        // high-breakout: breakout 0.9*0.5 + growth 0.2*0.5 = 0.55
        // low-breakout:  breakout 0.1*0.5 + growth 0.1*0.5 = 0.10
        RankingOrchestrator.RankResult result =
                ranker.rank(List.of("low-breakout", "high-breakout"), 10, false, "");

        assertThat(result.recommendations().get(0).getEntityId()).isEqualTo("high-breakout");
        assertThat(result.recommendations().get(1).getEntityId()).isEqualTo("low-breakout");
    }

    @Test
    void limitIsRespected() {
        RankingOrchestrator.RankResult result = ranker.rank(List.of("a", "b", "c"), 2, false, "");

        assertThat(result.recommendations()).hasSize(2);
    }

    @Test
    void debugModePropagatesFeatureValues() {
        RankingOrchestrator.RankResult result = ranker.rank(List.of("entity-x"), 10, true, "");

        Recommendation rec = result.recommendations().get(0);
        assertThat(rec.getFeatureValuesList()).isNotEmpty();
        assertThat(rec.getFeatureValuesList())
                .anyMatch(fv -> "growth_score".equals(fv.getFeatureRef().getKey()));
    }

    @Test
    void reasonRefBreakoutSetForHighBreakoutScore() {
        // entity-z has breakout_score = 0.9 → should get "breakout" reason
        RankingOrchestrator.RankResult result = ranker.rank(List.of("entity-z"), 10, false, "");

        Recommendation rec = result.recommendations().get(0);
        assertThat(rec.getReasonRefsList()).anyMatch(r -> "breakout".equals(r.getKey()));
    }

    @Test
    void emptyInputReturnsEmptyResult() {
        RankingOrchestrator.RankResult result = ranker.rank(List.of(), 10, false, "");

        assertThat(result.recommendations()).isEmpty();
        assertThat(result.policyVersion()).isEqualTo("none");
    }

    @Test
    void policyAndFeatureSetVersionSurfacedInResult() {
        RankingOrchestrator.RankResult result = ranker.rank(List.of("entity-x"), 10, false, "");

        assertThat(result.policyVersion()).isEqualTo("test-policy-v1");
        assertThat(result.featureSetVersion()).isEqualTo("v1");
    }

    @Test
    void perFeatureConfidenceGating() throws Exception {
        // Seed entity_feature with different confidences to test per-feature gating
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    "INSERT INTO feature_snapshot (version, feature_set_version, created_by) VALUES ('test-snap', 'v2', 'test')");
            stmt.execute(
                    "INSERT INTO active_feature_snapshot (surface, snapshot_ver, feature_set_version) VALUES ('default', 'test-snap', 'v2')");
            // high-conf entity: value=0.8, confidence=1.0 → contribution = 0.8 * 0.5 * 1.0 = 0.4
            stmt.execute(
                    "INSERT INTO entity_feature (tech_id, snapshot_ver, feature_set_version, feature_name, source_key, \"value\", confidence) VALUES ('high-conf', 'test-snap', 'v2', 'growth_score', 'composite', 0.8, 1.0)");
            // low-conf entity: value=0.8, confidence=0.2 → contribution = 0.8 * 0.5 * 0.2 = 0.08
            stmt.execute(
                    "INSERT INTO entity_feature (tech_id, snapshot_ver, feature_set_version, feature_name, source_key, \"value\", confidence) VALUES ('low-conf', 'test-snap', 'v2', 'growth_score', 'composite', 0.8, 0.2)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('high-conf', 0.5)");
            stmt.execute("INSERT INTO technology (id, quality_score) VALUES ('low-conf', 0.5)");
        }

        RankingOrchestrator.RankResult result =
                ranker.rank(List.of("high-conf", "low-conf"), 10, false, "");

        // high-conf should rank above low-conf (same value, different confidence)
        assertThat(result.recommendations().get(0).getEntityId()).isEqualTo("high-conf");
        assertThat(result.recommendations().get(0).getScore())
                .isGreaterThan(result.recommendations().get(1).getScore());
    }

    @Test
    void candidateSourceReasonsAreUnionedWithPrimaryReason() {
        RankingOrchestrator.RankResult result =
                ranker.rank(
                        List.of("entity-x"),
                        10,
                        new RankingOrchestrator.RankOptions(
                                false,
                                "",
                                null,
                                null,
                                Set.of(),
                                Map.of(
                                        "entity-x",
                                        new LinkedHashSet<>(
                                                List.of("graph_neighbor", "semantic_match")))));

        Recommendation rec = result.recommendations().get(0);
        assertThat(rec.getReasonRefsList().stream().map(r -> r.getKey()).toList())
                .containsExactly("trending", "graph_neighbor", "semantic_match");
    }

    @Test
    void qualityFallbackReasonStillAppendsAfterCandidateSourceReasons() {
        RankingOrchestrator.RankResult result =
                ranker.rank(
                        List.of("entity-x"),
                        10,
                        new RankingOrchestrator.RankOptions(
                                false,
                                "",
                                null,
                                null,
                                Set.of("entity-x"),
                                Map.of("entity-x", Set.of("graph_neighbor"))));

        Recommendation rec = result.recommendations().get(0);
        assertThat(rec.getReasonRefsList().stream().map(r -> r.getKey()).toList())
                .containsExactly("trending", "graph_neighbor", "quality_fallback");
    }
}
