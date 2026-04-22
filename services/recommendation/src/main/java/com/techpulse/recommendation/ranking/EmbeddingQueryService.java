package com.techpulse.recommendation.ranking;

import java.util.Collections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Retrieves technology candidates via pgvector approximate nearest neighbor search.
 *
 * <p>Uses the IVFFlat index on technology_embedding (V13) with cosine distance. This enables
 * semantic retrieval: given a seed entity, find the K most similar technologies by embedding
 * similarity.
 *
 * <p>Usage patterns:
 *
 * <ul>
 *   <li>"More like this" — given entity X, find similar technologies
 *   <li>Candidate retrieval — expand the candidate set for ranking with semantically related items
 *   <li>Diversity injection — find items far from the current result set
 * </ul>
 */
@Component
public class EmbeddingQueryService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingQueryService.class);

    private final JdbcTemplate jdbcTemplate;

    public EmbeddingQueryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Find the K nearest neighbors to a seed entity by embedding cosine similarity.
     *
     * @param seedEntityId the entity to find neighbors for
     * @param k number of neighbors to return
     * @param excludeIds entity IDs to exclude from results (e.g., already in candidate set)
     * @return list of SimilarEntity ordered by similarity descending
     */
    public List<SimilarEntity> findSimilar(String seedEntityId, int k, List<String> excludeIds) {
        try {
            // Set IVFFlat probes for better recall (default is 1, too aggressive)
            jdbcTemplate.execute("SET LOCAL ivfflat.probes = 10");

            String excludeClause = "";
            Object[] params;

            if (excludeIds != null && !excludeIds.isEmpty()) {
                // Build placeholder list for exclusion
                StringBuilder placeholders = new StringBuilder();
                for (int i = 0; i < excludeIds.size(); i++) {
                    if (i > 0) placeholders.append(",");
                    placeholders.append("?");
                }
                excludeClause = " AND te2.tech_id NOT IN (" + placeholders + ")";
                params = new Object[excludeIds.size() + 2];
                params[0] = seedEntityId;
                for (int i = 0; i < excludeIds.size(); i++) {
                    params[i + 1] = excludeIds.get(i);
                }
                params[params.length - 1] = k;
            } else {
                params = new Object[] {seedEntityId, k};
            }

            String sql =
                    """
                SELECT te2.tech_id,
                       1.0 - (te1.embedding <=> te2.embedding) AS similarity
                FROM technology_embedding te1
                JOIN technology_embedding te2 ON te2.tech_id != te1.tech_id
                WHERE te1.tech_id = ?
                """
                            + excludeClause
                            + """
                ORDER BY te1.embedding <=> te2.embedding
                LIMIT ?
                """;

            return jdbcTemplate.query(
                    sql,
                    (rs, rowNum) ->
                            new SimilarEntity(rs.getString("tech_id"), rs.getDouble("similarity")),
                    params);

        } catch (Exception e) {
            log.warn(
                    "Embedding similarity query failed for seed={}: {}",
                    seedEntityId,
                    e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Find the K nearest neighbors to a seed entity (no exclusions).
     *
     * @param seedEntityId the entity to find neighbors for
     * @param k number of neighbors to return
     * @return list of SimilarEntity ordered by similarity descending
     */
    public List<SimilarEntity> findSimilar(String seedEntityId, int k) {
        return findSimilar(seedEntityId, k, null);
    }

    /**
     * Check whether any embeddings exist in the database.
     *
     * @return true if at least one embedding row exists
     */
    public boolean hasEmbeddings() {
        try {
            Integer count =
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM technology_embedding LIMIT 1", Integer.class);
            return count != null && count > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public record SimilarEntity(String entityId, double similarity) {}
}
