package com.techpulse.recommendation.ranking;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads the active {@code ranking_policy} row and parses its JSONB weights column. */
@Component
public class RankingPolicyQueryService {

    private static final TypeReference<Map<String, Double>> WEIGHTS_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public RankingPolicyQueryService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public Optional<RankingPolicyRecord> findActivePolicy() {
        List<RankingPolicyRecord> rows =
                jdbcTemplate.query(
                        """
            SELECT version, feature_set_version, weights::text AS weights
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
                                    weights);
                        });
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
