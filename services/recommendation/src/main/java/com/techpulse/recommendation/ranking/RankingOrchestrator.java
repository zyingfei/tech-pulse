package com.techpulse.recommendation.ranking;

import com.techpulse.proto.recommendation.FeatureValue;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.registry.FeatureRef;
import com.techpulse.proto.registry.PolicyRef;
import com.techpulse.proto.registry.ReasonRef;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        return rank(
                entityIds,
                limit,
                new RankOptions(debug, sessionId, surface, null, Set.of(), Map.of()));
    }

    /**
     * Ranks the given entity IDs with an optional scorer override.
     *
     * @param scorerOverride "active" / "shadow" for lifecycle slots, an explicit model_id to pin a
     *     specific model, or null/blank to use the policy's default model. Hook for
     *     developer-facing A/B comparisons (see DiscoverTechnologiesRequest.scorer_override).
     */
    public RankResult rank(
            List<String> entityIds,
            int limit,
            boolean debug,
            String sessionId,
            String surface,
            String scorerOverride) {
        return rank(
                entityIds,
                limit,
                new RankOptions(debug, sessionId, surface, scorerOverride, Set.of(), Map.of()));
    }

    /**
     * Full ranking entry point.
     *
     * @param opts ranking options including {@code qualityFallbackIds}, the set of candidate IDs
     *     surfaced by {@link com.techpulse.recommendation.candidate.TrendingCandidateProvider}'s
     *     quality-fallback path on the {@code discover} surface. Items in this set receive an
     *     additional {@code reason_refs} entry with key {@code quality_fallback} so downstream
     *     consumers can tell an eligible trending entity apart from a quality-backfilled one.
     */
    public RankResult rank(List<String> entityIds, int limit, RankOptions opts) {
        boolean debug = opts.debug();
        String sessionId = opts.sessionId();
        String surface = opts.surface();
        String scorerOverride = opts.scorerOverride();
        Set<String> qualityFallbackIds =
                opts.qualityFallbackIds() == null ? Set.of() : opts.qualityFallbackIds();
        Map<String, Set<String>> candidateReasonKeys =
                opts.candidateReasonKeys() == null ? Map.of() : opts.candidateReasonKeys();

        if (entityIds.isEmpty()) {
            return new RankResult(List.of(), "none", "none", "");
        }

        RankingPolicyRecord policy =
                policyQueryService
                        .findPolicyForSurface(surface)
                        .orElseThrow(
                                () -> new IllegalStateException("No active ranking policy found"));

        Map<String, Map<String, FeatureEntry>> featuresByEntity =
                featureQueryService.loadFeaturesWithConfidence(entityIds, sessionId, surface);

        Scorer scorer;
        String scoredModelId;
        if (scorerOverride == null || scorerOverride.isBlank() || "active".equals(scorerOverride)) {
            // When the active policy has no model_ref pinned we're running
            // LinearScorer (feature-weighted sum). Surface a friendly label
            // so the UI can show "scored by baseline-linear" rather than
            // null — otherwise active mode looks like "unknown scorer" which
            // is confusing next to the named shadow model.
            scoredModelId =
                    policy.modelRef() == null || policy.modelRef().isBlank()
                            ? "baseline-linear"
                            : policy.modelRef();
            scorer = scorerFactory.resolveScorer(policy.modelRef());
        } else if ("shadow".equals(scorerOverride)) {
            ScorerFactory.ResolvedScorer rs = scorerFactory.resolveByStatus("shadow");
            scoredModelId = rs.modelId();
            scorer = rs.scorer();
        } else {
            scoredModelId = scorerOverride;
            scorer = scorerFactory.resolveScorer(scorerOverride);
        }

        List<Scorer.ScoredCandidate> scored;
        try {
            scored = scorer.score(entityIds, featuresByEntity, policy.weights());
        } catch (OnnxScorer.OnnxInferenceException e) {
            log.warn("ONNX inference failed, falling back to LinearScorer", e);
            scored =
                    scorerFactory
                            .resolveScorer(null)
                            .score(entityIds, featuresByEntity, policy.weights());
            scoredModelId = "";
        }

        scored.sort(Comparator.comparingDouble(Scorer.ScoredCandidate::score).reversed());

        int effectiveLimit = limit <= 0 ? scored.size() : Math.min(limit, scored.size());
        List<Recommendation> recommendations = new ArrayList<>(effectiveLimit);
        for (int i = 0; i < effectiveLimit; i++) {
            Scorer.ScoredCandidate candidate = scored.get(i);
            boolean isQualityFallback = qualityFallbackIds.contains(candidate.entityId());
            recommendations.add(
                    toProto(
                            candidate,
                            i + 1,
                            policy,
                            debug,
                            isQualityFallback,
                            candidateReasonKeys.get(candidate.entityId())));
        }

        return new RankResult(
                recommendations, policy.version(), policy.featureSetVersion(), scoredModelId);
    }

    /** Backward-compat overload without surface. */
    public RankResult rank(List<String> entityIds, int limit, boolean debug, String sessionId) {
        return rank(entityIds, limit, debug, sessionId, null);
    }

    private Recommendation toProto(
            Scorer.ScoredCandidate candidate,
            int rank,
            RankingPolicyRecord policy,
            boolean debug,
            boolean isQualityFallback,
            Set<String> candidateReasonKeys) {
        Recommendation.Builder builder =
                Recommendation.newBuilder()
                        .setEntityId(candidate.entityId())
                        .setScore((float) candidate.score())
                        .setRank(rank)
                        .setRankingPolicyRef(
                                PolicyRef.newBuilder()
                                        .setKey(policy.version())
                                        .setVersionId(policy.version()));
        builder.addAllReasonRefs(buildReasonRefs(candidate, candidateReasonKeys, isQualityFallback));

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

    private List<ReasonRef> buildReasonRefs(
            Scorer.ScoredCandidate candidate,
            Set<String> candidateReasonKeys,
            boolean isQualityFallback) {
        LinkedHashSet<String> reasonKeys = new LinkedHashSet<>();
        reasonKeys.add(primaryReasonRef(candidate).getKey());
        if (candidateReasonKeys != null) {
            reasonKeys.addAll(candidateReasonKeys);
        }
        if (isQualityFallback) {
            // Extra reason ref so clients can tell an eligible-trending entity
            // apart from a quality-backfilled one on the discover surface.
            reasonKeys.add("quality_fallback");
        }
        return reasonKeys.stream()
                .map(key -> ReasonRef.newBuilder().setKey(key).build())
                .toList();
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
            List<Recommendation> recommendations,
            String policyVersion,
            String featureSetVersion,
            String modelId) {
        /** Legacy constructor for callers that don't care about the scored model_id. */
        public RankResult(
                List<Recommendation> recommendations,
                String policyVersion,
                String featureSetVersion) {
            this(recommendations, policyVersion, featureSetVersion, "");
        }
    }

    /**
     * Bundle of ranking options so {@link #rank(List, int, RankOptions)} can evolve without
     * breaking callers. The legacy 5/6-arg overloads above delegate to this.
     *
     * @param debug populate {@code feature_values} on each recommendation
     * @param sessionId session identifier for session-aware Redis signals (may be empty)
     * @param surface surface identifier for policy/snapshot resolution (may be null)
     * @param scorerOverride "active" / "shadow" / "<model_id>" / null
     * @param qualityFallbackIds entity IDs that the TrendingCandidateProvider surfaced via its
     *     {@code discover} quality-fallback path; those rows receive an extra {@code reason_refs}
     *     entry with key {@code quality_fallback}.
     * @param candidateReasonKeys entity IDs mapped to candidate-source reason keys such as
     *     {@code graph_neighbor} and {@code semantic_match}; these are appended to the
     *     feature-derived primary reason in the ranked protobuf response.
     */
    public record RankOptions(
            boolean debug,
            String sessionId,
            String surface,
            String scorerOverride,
            Set<String> qualityFallbackIds,
            Map<String, Set<String>> candidateReasonKeys) {
        public RankOptions {
            qualityFallbackIds =
                    qualityFallbackIds == null ? Set.of() : Set.copyOf(qualityFallbackIds);
            candidateReasonKeys =
                    candidateReasonKeys == null
                            ? Map.of()
                            : candidateReasonKeys.entrySet().stream()
                                    .collect(
                                            java.util.stream.Collectors.collectingAndThen(
                                                    java.util.stream.Collectors.toMap(
                                                            Map.Entry::getKey,
                                                            entry ->
                                                                    Collections.unmodifiableSet(
                                                                            new LinkedHashSet<>(
                                                                                    entry.getValue())),
                                                            (left, right) -> left,
                                                            LinkedHashMap::new),
                                                    Collections::unmodifiableMap));
        }
    }
}
