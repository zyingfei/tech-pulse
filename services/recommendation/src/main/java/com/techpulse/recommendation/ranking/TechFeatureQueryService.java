package com.techpulse.recommendation.ranking;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Fetches per-entity feature values from the database.
 *
 * <p>Two-step resolution:
 *
 * <ol>
 *   <li>Resolve active snapshot: query active_feature_snapshot by surface, fall back to 'default'
 *   <li>Load features from entity_feature by resolved snapshot_ver
 * </ol>
 *
 * <p>Falls back to legacy tables (trend_summary + tech_graph_feature) when entity_feature has no
 * data for the entity. This maintains backward compatibility during the migration period.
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
     * Resolves the active snapshot_ver for the given surface with fallback to 'default'.
     *
     * @return snapshot_ver or null if no active snapshot exists
     */
    public String resolveActiveSnapshot(String surface) {
        if (surface != null && !surface.isBlank()) {
            try {
                String ver =
                        jdbcTemplate
                                .getJdbcTemplate()
                                .queryForObject(
                                        "SELECT snapshot_ver FROM active_feature_snapshot WHERE surface = ?",
                                        String.class,
                                        surface);
                if (ver != null) return ver;
            } catch (EmptyResultDataAccessException ignored) {
                // fall through to default
            }
        }
        try {
            return jdbcTemplate
                    .getJdbcTemplate()
                    .queryForObject(
                            "SELECT snapshot_ver FROM active_feature_snapshot WHERE surface = 'default'",
                            String.class);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    /**
     * Returns a map of {@code entityId → (featureName → FeatureEntry)} for the given entity list.
     *
     * <p>Reads from entity_feature (preferred) with fallback to legacy tables.
     */
    public Map<String, Map<String, FeatureEntry>> loadFeaturesWithConfidence(
            List<String> entityIds, String sessionId, String surface) {
        if (entityIds.isEmpty()) {
            return Map.of();
        }

        Map<String, Map<String, FeatureEntry>> result = new HashMap<>();
        for (String id : entityIds) {
            result.put(id, new HashMap<>());
        }

        String snapshotVer = resolveActiveSnapshot(surface);
        Set<String> loadedIds = new HashSet<>();

        if (snapshotVer != null) {
            loadedIds = loadFromEntityFeature(entityIds, snapshotVer, result);
        }

        // Partial fallback: load legacy tables only for entity IDs missing from entity_feature.
        List<String> missingIds = new ArrayList<>();
        for (String id : entityIds) {
            if (!loadedIds.contains(id)) {
                missingIds.add(id);
            }
        }
        if (!missingIds.isEmpty()) {
            loadFromLegacyTables(missingIds, result);
        }

        // Fill zero defaults for any feature not yet covered
        for (Map<String, FeatureEntry> features : result.values()) {
            features.putIfAbsent("pagerank", FeatureEntry.ZERO);
            features.putIfAbsent("bridge_score", FeatureEntry.ZERO);
            features.putIfAbsent("community_size", FeatureEntry.ZERO);
            features.putIfAbsent("semantic_similarity", FeatureEntry.ZERO);
            features.putIfAbsent("freshness_score", FeatureEntry.ZERO);
            features.putIfAbsent("growth_score", FeatureEntry.ZERO);
            features.putIfAbsent("momentum_score", FeatureEntry.ZERO);
            features.putIfAbsent("breakout_score", FeatureEntry.ZERO);
        }

        // Redis freshness/session boosts
        applyRedisBoosts(entityIds, sessionId, result);

        return result;
    }

    /**
     * Legacy API: returns featureName → Double (no confidence). Used by HeuristicRanker until fully
     * migrated.
     */
    public Map<String, Map<String, Double>> loadFeatures(List<String> entityIds, String sessionId) {
        Map<String, Map<String, FeatureEntry>> rich =
                loadFeaturesWithConfidence(entityIds, sessionId, null);
        Map<String, Map<String, Double>> flat = new HashMap<>();
        for (var entry : rich.entrySet()) {
            Map<String, Double> featureMap = new HashMap<>();
            for (var fe : entry.getValue().entrySet()) {
                featureMap.put(fe.getKey(), fe.getValue().value());
            }
            flat.put(entry.getKey(), featureMap);
        }
        return flat;
    }

    /**
     * Loads features from entity_feature for the given snapshot.
     *
     * @return set of entity IDs that had at least one entity_feature row
     */
    private Set<String> loadFromEntityFeature(
            List<String> entityIds,
            String snapshotVer,
            Map<String, Map<String, FeatureEntry>> result) {

        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("ids", entityIds);
        params.addValue("snapshotVer", snapshotVer);

        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList(
                        """
                SELECT ef.tech_id, ef.feature_name, ef."value", ef.confidence
                FROM entity_feature ef
                WHERE ef.tech_id IN (:ids)
                  AND ef.snapshot_ver = :snapshotVer
                  AND ef.source_key IN ('composite', 'graph')
                """,
                        params);

        Set<String> loadedIds = new HashSet<>();

        for (Map<String, Object> row : rows) {
            String techId = (String) row.get("tech_id");
            String featureName = (String) row.get("feature_name");
            double value = ((Number) row.get("value")).doubleValue();
            double confidence = ((Number) row.get("confidence")).doubleValue();

            loadedIds.add(techId);
            Map<String, FeatureEntry> features =
                    result.computeIfAbsent(techId, k -> new HashMap<>());
            features.put(featureName, new FeatureEntry(value, confidence));
        }

        // v1 backward compat: populate growth_score/momentum_score/breakout_score from 90d
        for (String id : loadedIds) {
            Map<String, FeatureEntry> features = result.get(id);
            if (features == null) continue;
            FeatureEntry growth90 = features.get("growth_90d");
            if (growth90 != null) features.putIfAbsent("growth_score", growth90);
            FeatureEntry momentum90 = features.get("momentum_90d");
            if (momentum90 != null) features.putIfAbsent("momentum_score", momentum90);
            FeatureEntry breakout90 = features.get("breakout_90d");
            if (breakout90 != null) features.putIfAbsent("breakout_score", breakout90);
        }

        return loadedIds;
    }

    private void loadFromLegacyTables(
            List<String> entityIds, Map<String, Map<String, FeatureEntry>> result) {

        MapSqlParameterSource params = new MapSqlParameterSource("ids", entityIds);

        // Trend features from trend_summary. Suppressed entities (V16) are
        // excluded so a stray caller passing a suppressed entity_id into
        // RankCandidates can't resurrect the row.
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
              AND t.suppressed_at IS NULL
            """,
                params,
                (rs) -> {
                    String id = rs.getString("id");
                    Map<String, FeatureEntry> features =
                            result.computeIfAbsent(id, k -> new HashMap<>());
                    features.put(
                            "freshness_score",
                            new FeatureEntry(rs.getDouble("freshness_score"), 1.0));
                    features.put(
                            "growth_score", new FeatureEntry(rs.getDouble("growth_score"), 1.0));
                    features.put(
                            "momentum_score",
                            new FeatureEntry(rs.getDouble("momentum_score"), 1.0));
                    features.put(
                            "breakout_score",
                            new FeatureEntry(rs.getDouble("breakout_score"), 1.0));
                });

        // Graph features from tech_graph_feature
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
                    Map<String, FeatureEntry> features =
                            result.computeIfAbsent(id, k -> new HashMap<>());
                    features.put("pagerank", new FeatureEntry(rs.getDouble("pagerank"), 1.0));
                    features.put(
                            "bridge_score", new FeatureEntry(rs.getDouble("bridge_score"), 1.0));
                    features.put(
                            "community_size", new FeatureEntry(rs.getInt("community_size"), 1.0));
                });
    }

    private void applyRedisBoosts(
            List<String> entityIds,
            String sessionId,
            Map<String, Map<String, FeatureEntry>> result) {

        if (redis == null || entityIds.isEmpty()) return;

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
                    Map<String, FeatureEntry> features = result.get(id);
                    if (features != null) {
                        FeatureEntry existing =
                                features.getOrDefault("freshness_score", FeatureEntry.ZERO);
                        features.put(
                                "freshness_score",
                                new FeatureEntry(existing.value() + boost, existing.confidence()));
                    }
                }
            }
        }

        // Session signal
        if (sessionId != null && !sessionId.isBlank()) {
            String sessionKey = "tp:session:" + sessionId;
            for (String id : entityIds) {
                Object count = redis.opsForHash().get(sessionKey, id);
                if (count != null) {
                    double sessionBoost = Math.min(0.15, Long.parseLong(count.toString()) * 0.05);
                    Map<String, FeatureEntry> features = result.get(id);
                    if (features != null) {
                        FeatureEntry existing =
                                features.getOrDefault("freshness_score", FeatureEntry.ZERO);
                        features.put(
                                "freshness_score",
                                new FeatureEntry(
                                        existing.value() + sessionBoost, existing.confidence()));
                    }
                }
            }
        }
    }
}
