package com.techpulse.recommendation.ranking;

import java.util.List;
import java.util.Map;

/**
 * Scores candidate entities given their features and a weight vector.
 *
 * <p>LinearScorer is the current implementation. OnnxScorer is deferred until real user-event data
 * exists.
 */
public interface Scorer {

    /**
     * Scores each candidate entity.
     *
     * @param entityIds candidates to score
     * @param features entityId → (featureName → FeatureEntry)
     * @param weights featureName → weight from the ranking policy
     * @return scored candidates (unordered — caller sorts)
     */
    List<ScoredCandidate> score(
            List<String> entityIds,
            Map<String, Map<String, FeatureEntry>> features,
            Map<String, Double> weights);

    record ScoredCandidate(String entityId, double score, Map<String, FeatureEntry> features) {}
}
