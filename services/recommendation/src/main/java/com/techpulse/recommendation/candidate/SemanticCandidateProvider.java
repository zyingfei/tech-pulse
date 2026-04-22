package com.techpulse.recommendation.candidate;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Vector-similarity candidate provider backed by pgvector.
 *
 * <p>Reads {@code technology_embedding.embedding} (384-dim all-MiniLM-L6-v2 vectors, IVFFlat
 * indexed) to surface entities that are semantically similar to the seed — crucially, similar by
 * meaning, not by co-occurrence. Fills the gap graph neighbours miss: AWS co-occurs with JavaScript
 * / Python / Postgres in SO survey lists, but the user asking "what's related to AWS" usually wants
 * GCP / Azure, which share the "cloud computing service" semantic neighbourhood rather than the
 * used-with graph.
 *
 * <p>No-op when seeds are empty or when seeds have no embedding row.
 */
@Component
public class SemanticCandidateProvider implements CandidateProvider {
    private static final Logger log = LoggerFactory.getLogger(SemanticCandidateProvider.class);

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public SemanticCandidateProvider(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String name() {
        return "semantic";
    }

    @Override
    public List<String> generateCandidates(CandidateContext context) {
        List<String> seeds = context.seedEntityIds();
        if (seeds.isEmpty()) {
            return List.of();
        }
        MapSqlParameterSource params =
                new MapSqlParameterSource()
                        .addValue("seeds", seeds)
                        .addValue("limit", Math.max(context.limitHint() * 2, 20));
        try {
            // <=> is pgvector's cosine-distance operator (smaller = more similar). Average the
            // seed embeddings so a multi-seed query returns a centroid-relative ranking rather
            // than neighbours of whichever seed happens to be first.
            // Join technology so semantically-similar phantom rows can't leak
            // into candidates. suppressed_at IS NULL is a NULL-safe predicate
            // against the V16 column default.
            return jdbcTemplate.queryForList(
                    """
                    WITH seed_vec AS (
                        SELECT AVG(embedding)::vector AS v
                        FROM technology_embedding
                        WHERE tech_id = ANY(:seeds)
                    )
                    SELECT te.tech_id AS id
                    FROM technology_embedding te
                    JOIN technology t ON t.id = te.tech_id
                    CROSS JOIN seed_vec s
                    WHERE te.tech_id != ALL(:seeds)
                      AND t.suppressed_at IS NULL
                      AND s.v IS NOT NULL
                    ORDER BY te.embedding <=> s.v
                    LIMIT :limit
                    """,
                    params,
                    String.class);
        } catch (Exception e) {
            // pgvector extension, table, or index missing — degrade gracefully. The main failure
            // mode today is a fresh environment that hasn't run Stage 6 yet.
            log.warn(
                    "[semantic] ANN query failed ({}). Skipping provider; upstream will fall back"
                            + " to graph neighbours / trending.",
                    e.getMessage());
            return List.of();
        }
    }
}
