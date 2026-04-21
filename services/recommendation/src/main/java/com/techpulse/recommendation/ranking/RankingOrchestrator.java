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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Orchestrates the ranking pipeline: load features → resolve policy → score → sort → build protos.
 *
 * <p>Uses {@link Scorer} interface (currently {@link LinearScorer}) with per-feature confidence
 * gating: contribution = value × weight × confidence.
 *
 * <p>ONNX/learned ranking is explicitly deferred to M5.
 */
@Component
public class RankingOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(RankingOrchestrator.class);

    private final RankingPolicyQueryService policyQueryService;
    private final TechFeatureQueryService featureQueryService;
    private final ScorerFactory scorerFactory;

    public RankingOrchestrator(
            RankingPolicyQueryService policyQueryService,
            TechFeatureQueryService featureQueryService,
            ScorerFactory scorerFactory) {
        this.policyQueryService = policyQueryService;
        this.featureQueryService = featureQueryService;
        this.scorerFactory = scorerFactory;
    }

    /**
     * Ranks the given entity IDs and returns ordered {@link Recommendation} protos.
     *
     * @param entityIds unordered candidates to score
     * @param limit maximum number of recommendations to return
     * @param debug when true, populates {@code feature_values} on each recommendation
     * @param sessionId session identifier for session-aware Redis signals (may be empty)
     * @param surface surface identifier for policy/snapshot resolution (may be null)
     * @return ranked list, best first
     */
    public RankResult rank(
            List<String> entityIds, int limit, boolean debug, String sessionId, String surface) {
        if (entityIds.isEmpty()) {
            return new RankResult(List.of(), "none", "none");
        }

        RankingPolicyRecord policy =
                policyQueryService
                        .findPolicyForSurface(surface)
                        .orElseThrow(
                                () -> new IllegalStateException("No active ranking policy found"));

        Map<String, Map<String, FeatureEntry>> featuresByEntity =
                featureQueryService.loadFeaturesWithConfidence(entityIds, sessionId, surface);

        Scorer scorer = scorerFactory.resolveScorer(policy.modelRef());
        List<Scorer.ScoredCandidate> scored;
        try {
            scored = scorer.score(entityIds, featuresByEntity, policy.weights());
        } catch (OnnxScorer.OnnxInferenceException e) {
            log.warn("ONNX inference failed, falling back to LinearScorer", e);
            scored = scorerFactory.resolveScorer(null)
                    .score(entityIds, featuresByEntity, policy.weights());
        }

        scored.sort(Comparator.comparingDouble(Scorer.ScoredCandidate::score).reversed());

        int effectiveLimit = limit <= 0 ? scored.size() : Math.min(limit, scored.size());
        List<Recommendation> recommendations = new ArrayList<>(effectiveLimit);
        for (int i = 0; i < effectiveLimit; i++) {
            Scorer.ScoredCandidate candidate = scored.get(i);
            recommendations.add(toProto(candidate, i + 1, policy, debug));
        }

        return new RankResult(recommendations, policy.version(), policy.featureSetVersion());
    }

    /** Backward-compat overload without surface. */
    public RankResult rank(List<String> entityIds, int limit, boolean debug, String sessionId) {
        return rank(entityIds, limit, debug, sessionId, null);
    }

    private Recommendation toProto(
            Scorer.ScoredCandidate candidate, int rank, RankingPolicyRecord policy, boolean debug) {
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
            for (Map.Entry<String, FeatureEntry> featureEntry : candidate.features().entrySet()) {
                double weight = policy.weights().getOrDefault(featureEntry.getKey(), 0.0);
                FeatureEntry fe = featureEntry.getValue();
                double contribution = fe.contribution(weight);
                builder.addFeatureValues(
                        FeatureValue.newBuilder()
                                .setFeatureRef(
                                        FeatureRef.newBuilder()
                                                .setKey(featureEntry.getKey())
                                                .setVersionId(policy.featureSetVersion()))
                                .setValue((float) fe.value())
                                .setWeight((float) weight)
                                .setContribution((float) contribution));
            }
        }

        return builder.build();
    }

    private ReasonRef primaryReasonRef(Scorer.ScoredCandidate candidate) {
        Map<String, FeatureEntry> f = candidate.features();
        double breakout = featureValue(f, "breakout_score", "breakout_7d", "breakout_90d");
        double growth = featureValue(f, "growth_score", "growth_7d", "growth_90d");
        double momentum = featureValue(f, "momentum_score", "momentum_7d", "momentum_90d");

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

    /** Get feature value, trying multiple possible keys (v2 windowed → v1 compat). */
    private double featureValue(Map<String, FeatureEntry> features, String... keys) {
        for (String key : keys) {
            FeatureEntry entry = features.get(key);
            if (entry != null && entry.value() != 0.0) {
                return entry.value();
            }
        }
        return 0.0;
    }

    public record RankResult(
            List<Recommendation> recommendations, String policyVersion, String featureSetVersion) {}
}
