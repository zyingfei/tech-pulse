package com.techpulse.recommendation.ranking;

import com.techpulse.proto.recommendation.FeatureValue;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.registry.FeatureRef;
import com.techpulse.proto.registry.PolicyRef;
import com.techpulse.proto.registry.ReasonRef;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Deterministic heuristic ranker: scores candidates via a weighted linear combination of feature
 * values, using weights from the active {@link RankingPolicyRecord}.
 *
 * <p>ONNX/learned ranking is explicitly deferred to M5.
 */
@Component
public class HeuristicRanker {

    private final RankingPolicyQueryService policyQueryService;
    private final TechFeatureQueryService featureQueryService;

    public HeuristicRanker(
            RankingPolicyQueryService policyQueryService,
            TechFeatureQueryService featureQueryService) {
        this.policyQueryService = policyQueryService;
        this.featureQueryService = featureQueryService;
    }

    /**
     * Ranks the given entity IDs and returns ordered {@link Recommendation} protos.
     *
     * @param entityIds unordered candidates to score
     * @param limit maximum number of recommendations to return
     * @param debug when true, populates {@code feature_values} on each recommendation
     * @param sessionId session identifier for session-aware Redis signals (may be empty)
     * @return ranked list, best first
     */
    public RankResult rank(List<String> entityIds, int limit, boolean debug, String sessionId) {
        if (entityIds.isEmpty()) {
            return new RankResult(List.of(), "none", "none");
        }

        RankingPolicyRecord policy =
                policyQueryService
                        .findActivePolicy()
                        .orElseThrow(
                                () -> new IllegalStateException("No active ranking policy found"));

        Map<String, Map<String, Double>> featuresByEntity =
                featureQueryService.loadFeatures(entityIds, sessionId);

        List<ScoredCandidate> scored = new ArrayList<>(entityIds.size());
        for (String entityId : entityIds) {
            Map<String, Double> features = featuresByEntity.getOrDefault(entityId, Map.of());
            double score = computeScore(features, policy.weights());
            scored.add(new ScoredCandidate(entityId, score, features));
        }

        scored.sort(Comparator.comparingDouble(ScoredCandidate::score).reversed());

        int effectiveLimit = limit <= 0 ? scored.size() : Math.min(limit, scored.size());
        List<Recommendation> recommendations = new ArrayList<>(effectiveLimit);
        for (int i = 0; i < effectiveLimit; i++) {
            ScoredCandidate candidate = scored.get(i);
            recommendations.add(toProto(candidate, i + 1, policy, debug));
        }

        return new RankResult(recommendations, policy.version(), policy.featureSetVersion());
    }

    private double computeScore(Map<String, Double> features, Map<String, Double> weights) {
        double score = 0.0;
        for (Map.Entry<String, Double> entry : weights.entrySet()) {
            double featureValue = features.getOrDefault(entry.getKey(), 0.0);
            score += featureValue * entry.getValue();
        }
        return score;
    }

    private Recommendation toProto(
            ScoredCandidate candidate, int rank, RankingPolicyRecord policy, boolean debug) {
        Recommendation.Builder builder =
                Recommendation.newBuilder()
                        .setEntityId(candidate.entityId())
                        .setScore((float) candidate.score())
                        .setRank(rank)
                        .setRankingPolicyRef(
                                PolicyRef.newBuilder()
                                        .setKey(policy.version())
                                        .setVersionId(policy.version()))
                        .addReasonRefs(primaryReasonRef(candidate));

        if (debug) {
            for (Map.Entry<String, Double> featureEntry : candidate.features().entrySet()) {
                double weight = policy.weights().getOrDefault(featureEntry.getKey(), 0.0);
                double contribution = featureEntry.getValue() * weight;
                builder.addFeatureValues(
                        FeatureValue.newBuilder()
                                .setFeatureRef(
                                        FeatureRef.newBuilder()
                                                .setKey(featureEntry.getKey())
                                                .setVersionId(policy.featureSetVersion()))
                                .setValue((float) featureEntry.getValue().doubleValue())
                                .setWeight((float) weight)
                                .setContribution((float) contribution));
            }
        }

        return builder.build();
    }

    private ReasonRef primaryReasonRef(ScoredCandidate candidate) {
        Map<String, Double> f = candidate.features();
        double breakout = f.getOrDefault("breakout_score", 0.0);
        double growth = f.getOrDefault("growth_score", 0.0);
        double momentum = f.getOrDefault("momentum_score", 0.0);

        if (breakout >= 0.4) {
            return ReasonRef.newBuilder().setKey("breakout").build();
        }
        if (growth >= 0.7) {
            return ReasonRef.newBuilder().setKey("trending").build();
        }
        if (momentum >= 0.5) {
            return ReasonRef.newBuilder().setKey("popular").build();
        }
        return ReasonRef.newBuilder().setKey("fresh").build();
    }

    private record ScoredCandidate(String entityId, double score, Map<String, Double> features) {}

    public record RankResult(
            List<Recommendation> recommendations, String policyVersion, String featureSetVersion) {}
}
