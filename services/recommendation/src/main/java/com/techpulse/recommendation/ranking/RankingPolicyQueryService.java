package com.techpulse.recommendation.ranking;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads ranking policies from the database.
 *
 * <p>Supports surface-aware lookup: tries exact surface match first, then falls back to a
 * null-surface active policy (the global default).
 */
@Component
public class RankingPolicyQueryService {

    private static final TypeReference<Map<String, Double>> WEIGHTS_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public RankingPolicyQueryService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /** Finds the active policy for the given surface, falling back to the global active policy. */
    public Optional<RankingPolicyRecord> findPolicyForSurface(String surface) {
        // Try surface-specific policy first
        if (surface != null && !surface.isBlank()) {
            Optional<RankingPolicyRecord> surfacePolicy = queryPolicy(surface);
            if (surfacePolicy.isPresent()) {
                return surfacePolicy;
            }
        }
        // Fall back to null-surface active policy (global default)
        return findActivePolicy();
    }

    /** Finds the global active policy (null-surface or any active policy). */
    public Optional<RankingPolicyRecord> findActivePolicy() {
        List<RankingPolicyRecord> rows =
                jdbcTemplate.query(
                        """
            SELECT version, feature_set_version, weights::text AS weights, model_ref
            FROM ranking_policy
            WHERE is_active = TRUE AND (surface IS NULL OR surface = '')
            ORDER BY created_at DESC
            LIMIT 1
            """,
                        (rs, rowNum) -> {
                            String weightsJson = rs.getString("weights");
                            Map<String, Double> weights = parseWeights(weightsJson);
                            return new RankingPolicyRecord(
                                    rs.getString("version"),
                                    rs.getString("feature_set_version"),
                                    weights,
                                    rs.getString("model_ref"));
                        });
        if (!rows.isEmpty()) {
            return Optional.of(rows.get(0));
        }
        // Last resort: any active policy regardless of surface
        rows =
                jdbcTemplate.query(
                        """
            SELECT version, feature_set_version, weights::text AS weights, model_ref
            FROM ranking_policy
            WHERE is_active = TRUE
            ORDER BY created_at DESC
            LIMIT 1
            """,
                        (rs, rowNum) -> {
                            String weightsJson = rs.getString("weights");
                            Map<String, Double> weights = parseWeights(weightsJson);
                            return new RankingPolicyRecord(
                                    rs.getString("version"),
                                    rs.getString("feature_set_version"),
                                    weights,
                                    rs.getString("model_ref"));
                        });
        return rows.stream().findFirst();
    }

    private Optional<RankingPolicyRecord> queryPolicy(String surface) {
        List<RankingPolicyRecord> rows =
                jdbcTemplate.query(
                        """
            SELECT version, feature_set_version, weights::text AS weights, model_ref
            FROM ranking_policy
            WHERE is_active = TRUE AND surface = ?
            ORDER BY created_at DESC
            LIMIT 1
            """,
                        (rs, rowNum) -> {
                            String weightsJson = rs.getString("weights");
                            Map<String, Double> weights = parseWeights(weightsJson);
                            return new RankingPolicyRecord(
                                    rs.getString("version"),
                                    rs.getString("feature_set_version"),
                                    weights,
                                    rs.getString("model_ref"));
                        },
                        surface);
        return rows.stream().findFirst();
    }

    private Map<String, Double> parseWeights(String json) {
        try {
            return objectMapper.readValue(json, WEIGHTS_TYPE);
        } catch (Exception e) {
            return Map.of();
        }
    }
}
