package com.techpulse.recommendation.candidate;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class TrendingCandidateProviderTest {

    /**
     * Set up a shared H2 schema mirroring the V1..V16 shape we care about for
     * eligibility tests: a {@code technology} table with {@code quality_score}
     * and {@code suppressed_at}, plus {@code trend_summary}.
     */
    private static JdbcTemplate freshJdbc(String dbName) throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
                    CREATE TABLE IF NOT EXISTS technology (
                        id TEXT PRIMARY KEY,
                        quality_score FLOAT DEFAULT 0.0,
                        suppressed_at TIMESTAMP WITH TIME ZONE NULL)
                    """);
            stmt.execute(
                    """
                    CREATE TABLE IF NOT EXISTS trend_summary (
                        tech_id TEXT PRIMARY KEY,
                        growth_score FLOAT DEFAULT 0.0,
                        momentum_score FLOAT DEFAULT 0.0,
                        breakout_score FLOAT DEFAULT 0.0)
                    """);
            stmt.execute("DELETE FROM trend_summary");
            stmt.execute("DELETE FROM technology");
        }
        return new JdbcTemplate(dataSource);
    }

    @Test
    void returnsEntitiesOrderedByCompositeScore() throws Exception {
        JdbcTemplate jdbc = freshJdbc("trending_test");
        jdbc.execute("INSERT INTO technology (id) VALUES ('low'), ('high')");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('low', 0.1, 0.1, 0.0)");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('high', 0.9, 0.8, 0.7)");

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);

        CandidateContext ctx = new CandidateContext("", java.util.List.of(), 10);
        java.util.List<String> candidates = provider.generateCandidates(ctx);

        // Both have composite > 0 → both eligible under default surface.
        assertThat(candidates).containsExactly("high", "low");
    }

    @Test
    void emptyTableReturnsEmptyList() throws Exception {
        JdbcTemplate jdbc = freshJdbc("trending_empty");

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);

        CandidateContext ctx = new CandidateContext("", java.util.List.of(), 5);
        java.util.List<String> candidates = provider.generateCandidates(ctx);

        assertThat(candidates).isEmpty();
    }

    @Test
    void entityWithoutTrendSummaryRowIsExcluded() throws Exception {
        // Regression test for the discover=alphabetical-junk bug: previously a
        // LEFT JOIN kept all technologies in the pool even when trend_summary
        // was empty, and the COALESCE-to-zero ORDER BY degenerated into
        // alphabetical order (Singularity, ASP.NET, Assembly, Phoenix, Ring).
        JdbcTemplate jdbc = freshJdbc("trending_noright");
        jdbc.execute("INSERT INTO technology (id) VALUES ('no-trend'), ('has-trend')");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('has-trend', 0.5, 0.4, 0.3)");

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        java.util.List<String> candidates =
                provider.generateCandidates(new CandidateContext("", java.util.List.of(), 10));

        assertThat(candidates).containsExactly("has-trend");
    }

    @Test
    void suppressedEntitiesAreFilteredOut() throws Exception {
        JdbcTemplate jdbc = freshJdbc("trending_suppressed");
        jdbc.execute(
                "INSERT INTO technology (id, suppressed_at) VALUES ('phantom', CURRENT_TIMESTAMP)");
        jdbc.execute("INSERT INTO technology (id) VALUES ('real')");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('phantom', 0.9, 0.9, 0.9),"
                        + " ('real',    0.5, 0.5, 0.5)");

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        java.util.List<String> candidates =
                provider.generateCandidates(new CandidateContext("", java.util.List.of(), 10));

        assertThat(candidates).containsExactly("real");
    }

    @Test
    void trendingNowRequiresBreakoutAboveZero() throws Exception {
        JdbcTemplate jdbc = freshJdbc("trending_now");
        jdbc.execute("INSERT INTO technology (id) VALUES ('no-breakout'), ('with-breakout')");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('no-breakout', 0.9, 0.9, 0.0),"
                        + " ('with-breakout', 0.1, 0.1, 0.3)");

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        TrendingCandidateProvider.Outcome outcome =
                provider.generateDetailed(
                        new CandidateContext("", java.util.List.of(), 10, "trending_now"));

        assertThat(outcome.candidates()).containsExactly("with-breakout");
        assertThat(outcome.qualityFallbackIds()).isEmpty();
    }

    @Test
    void trendingNowNeverFallsBackAndRecordsShortfall() throws Exception {
        JdbcTemplate jdbc = freshJdbc("trending_now_shortfall");
        // Three entities: only one has a breakout; the others should not be
        // padded in via quality fallback, and the outcome must record the
        // shortfall.
        jdbc.execute(
                "INSERT INTO technology (id, quality_score) VALUES"
                        + " ('no-breakout', 0.9), ('with-breakout', 0.1), ('high-quality', 0.99)");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('no-breakout', 0.9, 0.9, 0.0),"
                        + " ('with-breakout', 0.0, 0.0, 0.1)");
        // high-quality has NO trend_summary row at all — must not leak in.

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        // limitHint=20 → requested = max(20*2, 40) = 40. We have 1 eligible; expect shortfall.
        TrendingCandidateProvider.Outcome outcome =
                provider.generateDetailed(
                        new CandidateContext("", java.util.List.of(), 20, "trending_now"));

        assertThat(outcome.candidates()).containsExactly("with-breakout");
        assertThat(outcome.qualityFallbackIds()).isEmpty();
        assertThat(outcome.shortfall()).isNotNull();
        assertThat(outcome.shortfall().actual()).isEqualTo(1);
        assertThat(outcome.shortfall().requested()).isEqualTo(40);
        assertThat(outcome.shortfall().surface()).isEqualTo("trending_now");
    }

    @Test
    void trendingNowWithZeroEligibleReturnsEmptyAndRecordsShortfall() throws Exception {
        JdbcTemplate jdbc = freshJdbc("trending_now_zero");
        jdbc.execute("INSERT INTO technology (id, quality_score) VALUES ('a', 0.9), ('b', 0.8)");
        // No trend_summary rows at all.

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        TrendingCandidateProvider.Outcome outcome =
                provider.generateDetailed(
                        new CandidateContext("", java.util.List.of(), 10, "trending_now"));

        assertThat(outcome.candidates()).isEmpty();
        assertThat(outcome.qualityFallbackIds()).isEmpty();
        assertThat(outcome.shortfall()).isNotNull();
        assertThat(outcome.shortfall().actual()).isZero();
        assertThat(outcome.shortfall().surface()).isEqualTo("trending_now");
    }

    @Test
    void discoverRequiresMomentumAndFallsBackToQuality() throws Exception {
        JdbcTemplate jdbc = freshJdbc("discover_fallback");
        // eligible: momentum > 0
        jdbc.execute(
                "INSERT INTO technology (id, quality_score) VALUES"
                        + " ('trendy',       0.10),"
                        + " ('also-trendy',  0.15),"
                        + " ('quality-1',    0.99),"
                        + " ('quality-2',    0.80),"
                        + " ('quality-3',    0.50)");
        jdbc.execute(
                "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                        + " VALUES ('trendy', 0.3, 0.5, 0.0),"
                        + " ('also-trendy', 0.1, 0.4, 0.0)");

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        // limitHint=5 → requested = max(5*2, 40) = 40 — far more than our pool
        // so the fallback path is exercised.
        TrendingCandidateProvider.Outcome outcome =
                provider.generateDetailed(
                        new CandidateContext("", java.util.List.of(), 5, "discover"));

        // Eligible trending entities come first (ordered by composite score)
        // then quality-score DESC pads to requested; fallback IDs are reported.
        assertThat(outcome.candidates()).startsWith("trendy", "also-trendy");
        assertThat(outcome.candidates())
                .contains("quality-1", "quality-2", "quality-3");
        assertThat(outcome.qualityFallbackIds())
                .containsExactlyInAnyOrder("quality-1", "quality-2", "quality-3");
        // discover DOES fall back, so no shortfall is recorded.
        assertThat(outcome.shortfall()).isNull();
    }

    @Test
    void discoverFallbackSkipsSuppressedEntities() throws Exception {
        JdbcTemplate jdbc = freshJdbc("discover_fallback_suppressed");
        jdbc.execute(
                "INSERT INTO technology (id, quality_score, suppressed_at) VALUES"
                        + " ('phantom', 0.99, CURRENT_TIMESTAMP)");
        jdbc.execute("INSERT INTO technology (id, quality_score) VALUES ('real', 0.5)");
        // No trend_summary rows — exercises the pure-fallback branch.

        TrendingCandidateProvider provider = new TrendingCandidateProvider(jdbc);
        TrendingCandidateProvider.Outcome outcome =
                provider.generateDetailed(
                        new CandidateContext("", java.util.List.of(), 5, "discover"));

        assertThat(outcome.candidates()).containsExactly("real");
        assertThat(outcome.qualityFallbackIds()).containsExactly("real");
    }
}
