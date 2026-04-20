package com.techpulse.recommendation.ranking;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Fetches per-entity feature values from the database.
 *
 * <p>Feature sources:
 *
 * <ul>
 *   <li>{@code trend_summary} — growth_score, momentum_score, breakout_score, freshness_score
 *       (proxied from quality_score)
 *   <li>{@code tech_graph_feature} — pagerank, bridge_score, community_size; populated by the
 *       offline feature job ({@code compute_graph_features.py}). Falls back to 0.0 if no snapshot
 *       row exists.
 * </ul>
 *
 * <p>The feature order is NOT hard-coded here — the ranker always keys by name, and the {@code
 * FeatureRegistryQueryService} owns the ordered feature_definition contract.
 */
@Component
public class TechFeatureQueryService {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private StringRedisTemplate redis;

    public TechFeatureQueryService(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Returns a map of {@code entityId → (featureName → value)} for the given entity list.
     *
     * <p>Unknown features default to 0.0. Entities with no rows also get a zero-filled map.
     */
    public Map<String, Map<String, Double>> loadFeatures(List<String> entityIds, String sessionId) {
        if (entityIds.isEmpty()) {
            return Map.of();
        }

        Map<String, Map<String, Double>> result = new HashMap<>();
        for (String id : entityIds) {
            result.put(id, new HashMap<>());
        }

        MapSqlParameterSource params = new MapSqlParameterSource("ids", entityIds);

        // Trend features + freshness proxy from quality_score.
        jdbcTemplate.query(
                """
        SELECT
          t.id,
          COALESCE(t.quality_score, 0.0)   AS freshness_score,
          COALESCE(ts.growth_score, 0.0)    AS growth_score,
          COALESCE(ts.momentum_score, 0.0)  AS momentum_score,
          COALESCE(ts.breakout_score, 0.0)  AS breakout_score
        FROM technology t
        LEFT JOIN trend_summary ts ON ts.tech_id = t.id
        WHERE t.id IN (:ids)
        """,
                params,
                (rs) -> {
                    String id = rs.getString("id");
                    Map<String, Double> features = result.computeIfAbsent(id, k -> new HashMap<>());
                    features.put("freshness_score", rs.getDouble("freshness_score"));
                    features.put("growth_score", rs.getDouble("growth_score"));
                    features.put("momentum_score", rs.getDouble("momentum_score"));
                    features.put("breakout_score", rs.getDouble("breakout_score"));
                });

        // Graph features from the latest offline snapshot (most recent snapshot per entity).
        // ROW_NUMBER() is used instead of DISTINCT ON for H2/PostgreSQL portability.
        jdbcTemplate.query(
                """
        SELECT tech_id, pagerank, bridge_score, community_size
        FROM (
            SELECT gf.tech_id, gf.pagerank, gf.bridge_score, gf.community_size,
                   ROW_NUMBER() OVER (PARTITION BY gf.tech_id ORDER BY gf.computed_at DESC) AS rn
            FROM tech_graph_feature gf
            WHERE gf.tech_id IN (:ids)
        ) ranked
        WHERE rn = 1
        """,
                params,
                (rs) -> {
                    String id = rs.getString("tech_id");
                    Map<String, Double> features = result.computeIfAbsent(id, k -> new HashMap<>());
                    features.put("pagerank", rs.getDouble("pagerank"));
                    features.put("bridge_score", rs.getDouble("bridge_score"));
                    features.put("community_size", (double) rs.getInt("community_size"));
                });

        // Fill zero defaults for any feature not yet covered (e.g. semantic_similarity is
        // per-query).
        for (Map<String, Double> features : result.values()) {
            features.putIfAbsent("pagerank", 0.0);
            features.putIfAbsent("bridge_score", 0.0);
            features.putIfAbsent("community_size", 0.0);
            features.putIfAbsent("semantic_similarity", 0.0);
            features.putIfAbsent("freshness_score", 0.0);
            features.putIfAbsent("growth_score", 0.0);
            features.putIfAbsent("momentum_score", 0.0);
            features.putIfAbsent("breakout_score", 0.0);
        }

        // Redis freshness boost: normalize sorted set score to [0.0, 0.2] range
        if (redis != null && !entityIds.isEmpty()) {
            Set<String> allIds = result.keySet();
            Double maxScore =
                    allIds.stream()
                            .map(id -> redis.opsForZSet().score("tp:fresh:global", id))
                            .filter(Objects::nonNull)
                            .max(Double::compare)
                            .orElse(null);
            if (maxScore != null && maxScore > 0) {
                for (String id : entityIds) {
                    Double score = redis.opsForZSet().score("tp:fresh:global", id);
                    if (score != null) {
                        double boost = Math.min(0.2, score / maxScore * 0.2);
                        result.get(id).merge("freshness_score", boost, Double::sum);
                    }
                }
            }
            // Session signal: boost entities the session has interacted with
            if (sessionId != null && !sessionId.isBlank()) {
                String sessionKey = "tp:session:" + sessionId;
                for (String id : entityIds) {
                    Object count = redis.opsForHash().get(sessionKey, id);
                    if (count != null) {
                        double sessionBoost =
                                Math.min(0.15, Long.parseLong(count.toString()) * 0.05);
                        result.get(id).merge("freshness_score", sessionBoost, Double::sum);
                    }
                }
            }
        }

        return result;
    }
}
