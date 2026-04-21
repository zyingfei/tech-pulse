package com.techpulse.recommendation.ranking;

import java.util.Map;

/**
 * Snapshot of a {@code ranking_policy} row from the database.
 *
 * @param version policy version string (e.g. "default-prod-v1")
 * @param featureSetVersion the feature set this policy was authored against
 * @param weights feature-name → weight mapping parsed from the JSONB column
 * @param modelRef optional model_registry_entry.model_id for ONNX scoring (null = LinearScorer)
 */
public record RankingPolicyRecord(
        String version, String featureSetVersion, Map<String, Double> weights, String modelRef) {}
