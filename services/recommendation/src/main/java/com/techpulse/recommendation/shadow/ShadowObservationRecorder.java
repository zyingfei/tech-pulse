package com.techpulse.recommendation.shadow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.proto.recommendation.Recommendation;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

public interface ShadowObservationRecorder {

    void record(Observation observation);

    void recordFailure(FailureObservation failureObservation);

    record Observation(
            String requestId,
            String surfaceScope,
            String modelFamily,
            String activeModelId,
            String shadowModelId,
            String policyVersion,
            String featureSetVersion,
            String featureSchemaHash,
            String candidateSetHash,
            List<Recommendation> activeRecommendations,
            List<Recommendation> shadowRecommendations,
            int activeLatencyMs,
            int shadowLatencyMs) {}

    record FailureObservation(
            String requestId,
            String surfaceScope,
            String modelFamily,
            String activeModelId,
            String shadowModelId,
            String policyVersion,
            String featureSetVersion,
            String featureSchemaHash,
            String candidateSetHash,
            Map<String, Object> error) {}
}

@Component
class JdbcShadowObservationRecorder implements ShadowObservationRecorder {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcShadowObservationRecorder(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void record(Observation observation) {
        jdbcTemplate.update(
                """
                INSERT INTO shadow_eval_observation (
                    request_id,
                    surface_scope,
                    model_family,
                    active_model_id,
                    shadow_model_id,
                    policy_version,
                    feature_set_version,
                    feature_schema_hash,
                    candidate_set_hash,
                    active_ranked_ids_json,
                    shadow_ranked_ids_json,
                    active_scores_json,
                    shadow_scores_json,
                    active_latency_ms,
                    shadow_latency_ms,
                    error_json
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)
                """,
                observation.requestId(),
                observation.surfaceScope(),
                observation.modelFamily(),
                observation.activeModelId(),
                observation.shadowModelId(),
                observation.policyVersion(),
                observation.featureSetVersion(),
                observation.featureSchemaHash(),
                observation.candidateSetHash(),
                writeJson(toRankedIds(observation.activeRecommendations())),
                writeJson(toRankedIds(observation.shadowRecommendations())),
                writeJson(toScores(observation.activeRecommendations())),
                writeJson(toScores(observation.shadowRecommendations())),
                observation.activeLatencyMs(),
                observation.shadowLatencyMs());
    }

    @Override
    public void recordFailure(FailureObservation failureObservation) {
        jdbcTemplate.update(
                """
                INSERT INTO shadow_eval_observation (
                    request_id,
                    surface_scope,
                    model_family,
                    active_model_id,
                    shadow_model_id,
                    policy_version,
                    feature_set_version,
                    feature_schema_hash,
                    candidate_set_hash,
                    error_json
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                failureObservation.requestId(),
                failureObservation.surfaceScope(),
                failureObservation.modelFamily(),
                failureObservation.activeModelId(),
                failureObservation.shadowModelId(),
                failureObservation.policyVersion(),
                failureObservation.featureSetVersion(),
                failureObservation.featureSchemaHash(),
                failureObservation.candidateSetHash(),
                writeJson(failureObservation.error()));
    }

    private List<String> toRankedIds(List<Recommendation> recommendations) {
        return recommendations.stream().map(Recommendation::getEntityId).toList();
    }

    private List<Float> toScores(List<Recommendation> recommendations) {
        return recommendations.stream().map(Recommendation::getScore).toList();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize shadow observation payload", e);
        }
    }
}
