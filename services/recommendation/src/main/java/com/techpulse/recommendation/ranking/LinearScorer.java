package com.techpulse.recommendation.ranking;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Linear scorer: contribution = value × weight × confidence (per-feature confidence gating).
 *
 * <p>This is the correct production formula. Each feature's confidence gates its own contribution,
 * rather than using a blanket avg_confidence multiplier. An entity with one high-confidence feature
 * and one low-confidence feature will get partial credit.
 */
@Component
public class LinearScorer implements Scorer {

    @Override
    public List<ScoredCandidate> score(
            List<String> entityIds,
            Map<String, Map<String, FeatureEntry>> features,
            Map<String, Double> weights) {

        List<ScoredCandidate> results = new ArrayList<>(entityIds.size());

        for (String entityId : entityIds) {
            Map<String, FeatureEntry> entityFeatures =
                    features.getOrDefault(entityId, Map.of());
            double score = 0.0;

            for (Map.Entry<String, Double> weightEntry : weights.entrySet()) {
                FeatureEntry feature =
                        entityFeatures.getOrDefault(weightEntry.getKey(), FeatureEntry.ZERO);
                score += feature.contribution(weightEntry.getValue());
            }

            results.add(new ScoredCandidate(entityId, score, entityFeatures));
        }

        return results;
    }
}
