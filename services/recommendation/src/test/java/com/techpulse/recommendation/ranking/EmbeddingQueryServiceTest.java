package com.techpulse.recommendation.ranking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Unit tests for EmbeddingQueryService.
 *
 * <p>Uses H2 with a simplified schema (no vector column). Only tests the metadata/fallback paths —
 * actual ANN queries require PostgreSQL with pgvector.
 */
class EmbeddingQueryServiceTest {

    private EmbeddingQueryService service;
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:embed_test_"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        jdbcTemplate = new JdbcTemplate(ds);

        // Simplified schema — H2 doesn't support pgvector, so no vector column
        jdbcTemplate.execute(
                """
                CREATE TABLE technology_embedding (
                    tech_id TEXT PRIMARY KEY,
                    version TEXT NOT NULL,
                    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
                )
                """);

        service = new EmbeddingQueryService(jdbcTemplate);
    }

    @Test
    void hasEmbeddings_emptyTable_returnsFalse() {
        assertThat(service.hasEmbeddings()).isFalse();
    }

    @Test
    void hasEmbeddings_withData_returnsTrue() {
        jdbcTemplate.update(
                "INSERT INTO technology_embedding (tech_id, version) VALUES (?, ?)",
                "rust",
                "all-MiniLM-L6-v2");

        assertThat(service.hasEmbeddings()).isTrue();
    }

    @Test
    void findSimilar_gracefulFailureOnMissingVector() {
        // Without pgvector, the query will fail — should return empty list, not throw
        List<EmbeddingQueryService.SimilarEntity> results = service.findSimilar("rust", 5);
        assertThat(results).isEmpty();
    }

    @Test
    void findSimilar_withExclusions_gracefulFailure() {
        List<EmbeddingQueryService.SimilarEntity> results =
                service.findSimilar("rust", 5, List.of("go", "python"));
        assertThat(results).isEmpty();
    }
}
