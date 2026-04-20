package com.techpulse.recommendation.candidate;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class TrendingCandidateProviderTest {

    @Test
    void returnsEntitiesOrderedByCompositeScore() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:trending_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
          CREATE TABLE IF NOT EXISTS technology (
              id TEXT PRIMARY KEY, quality_score FLOAT DEFAULT 0.0)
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
            stmt.execute("INSERT INTO technology (id) VALUES ('low'), ('high')");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                            + " VALUES ('low', 0.1, 0.1, 0.0)");
            stmt.execute(
                    "INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score)"
                            + " VALUES ('high', 0.9, 0.8, 0.7)");
        }

        TrendingCandidateProvider provider =
                new TrendingCandidateProvider(new JdbcTemplate(dataSource));

        CandidateContext ctx = new CandidateContext("", java.util.List.of(), 10);
        java.util.List<String> candidates = provider.generateCandidates(ctx);

        assertThat(candidates).containsExactly("high", "low");
    }

    @Test
    void emptyTableReturnsEmptyList() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:trending_empty;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    """
          CREATE TABLE IF NOT EXISTS technology (
              id TEXT PRIMARY KEY, quality_score FLOAT DEFAULT 0.0)
          """);
            stmt.execute(
                    """
          CREATE TABLE IF NOT EXISTS trend_summary (
              tech_id TEXT PRIMARY KEY,
              growth_score FLOAT DEFAULT 0.0,
              momentum_score FLOAT DEFAULT 0.0,
              breakout_score FLOAT DEFAULT 0.0)
          """);
        }

        TrendingCandidateProvider provider =
                new TrendingCandidateProvider(new JdbcTemplate(dataSource));

        CandidateContext ctx = new CandidateContext("", java.util.List.of(), 5);
        java.util.List<String> candidates = provider.generateCandidates(ctx);

        assertThat(candidates).isEmpty();
    }
}
