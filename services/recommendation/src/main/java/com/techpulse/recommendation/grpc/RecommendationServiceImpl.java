package com.techpulse.recommendation.grpc;

import com.google.protobuf.Timestamp;
import com.techpulse.proto.common.CandidateShortfall;
import com.techpulse.proto.common.ResponseMetadata;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.ExplainRankingRequest;
import com.techpulse.proto.recommendation.ExplainRankingResponse;
import com.techpulse.proto.recommendation.RankCandidatesRequest;
import com.techpulse.proto.recommendation.RankCandidatesResponse;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import com.techpulse.proto.registry.FeatureRef;
import com.techpulse.proto.registry.PolicyRef;
import com.techpulse.recommendation.candidate.CandidateContext;
import com.techpulse.recommendation.candidate.CandidateProvider;
import com.techpulse.recommendation.candidate.TrendingCandidateProvider;
import com.techpulse.recommendation.ranking.RankingOrchestrator;
import com.techpulse.recommendation.ranking.RankingOrchestrator.RankOptions;
import com.techpulse.recommendation.ranking.RankingOrchestrator.RankResult;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class RecommendationServiceImpl
        extends RecommendationServiceGrpc.RecommendationServiceImplBase {

    private final List<CandidateProvider> candidateProviders;
    private final RankingOrchestrator ranker;

    public RecommendationServiceImpl(
            List<CandidateProvider> candidateProviders, RankingOrchestrator ranker) {
        this.candidateProviders = candidateProviders;
        this.ranker = ranker;
    }

    @Override
    public void discoverTechnologies(
            DiscoverTechnologiesRequest request,
            StreamObserver<DiscoverTechnologiesResponse> responseObserver) {

        int limit = request.getLimit() > 0 ? request.getLimit() : 10;
        boolean debug = request.getContext().getDebug();
        String sessionId = request.getContext().getSessionId();
        String surface = request.getSurface().isEmpty() ? null : request.getSurface();
        String scorerOverride = request.getScorerOverride();

        CandidateContext ctx =
                new CandidateContext(
                        request.getQuery(), request.getSeedEntityIdsList(), limit, surface);

        CandidateGatherResult gather = gatherCandidates(ctx);
        RankOptions opts =
                new RankOptions(
                        debug,
                        sessionId,
                        surface,
                        scorerOverride,
                        request.getContext().getRequestId(),
                        gather.qualityFallbackIds,
                        gather.candidateReasonKeys);
        RankResult result = ranker.rank(gather.candidates, limit, opts);

        DiscoverTechnologiesResponse.Builder resp =
                DiscoverTechnologiesResponse.newBuilder()
                        .addAllRecommendations(result.recommendations())
                        .setMetadata(buildMetadata(result, gather.shortfall));
        if (usesSlotScopedScorer(surface) && !result.activeModelId().isEmpty()) {
            resp.setActiveModelVersion(result.activeModelId());
        }

        // Developer-facing A/B side-by-side: rank the same candidate pool with the *other*
        // scorer (shadow when the primary was active, and vice versa) and return it on
        // shadow_recommendations. UI can show both lists + Kendall-tau divergence.
        if (request.getIncludeShadow()) {
            String primary =
                    scorerOverride == null || scorerOverride.isBlank() ? "active" : scorerOverride;
            String alternate = "shadow".equals(primary) ? "active" : "shadow";
            RankOptions altOpts =
                    new RankOptions(
                            debug,
                            sessionId,
                            surface,
                            alternate,
                            request.getContext().getRequestId(),
                            gather.qualityFallbackIds,
                            gather.candidateReasonKeys);
            RankResult shadow = ranker.rank(gather.candidates, limit, altOpts);
            resp.addAllShadowRecommendations(shadow.recommendations())
                    .setShadowMetadata(buildMetadata(shadow, gather.shortfall));
        }

        responseObserver.onNext(resp.build());
        responseObserver.onCompleted();
    }

    @Override
    public void rankCandidates(
            RankCandidatesRequest request,
            StreamObserver<RankCandidatesResponse> responseObserver) {

        List<String> entityIds = request.getEntityIdsList();
        boolean debug = request.getContext().getDebug();
        String surface = request.getSurface().isEmpty() ? null : request.getSurface();

        RankResult result =
                ranker.rank(
                        entityIds,
                        entityIds.size(),
                        debug,
                        request.getContext().getSessionId(),
                        surface);

        responseObserver.onNext(
                RankCandidatesResponse.newBuilder()
                        .addAllRankedResults(result.recommendations())
                        .setMetadata(buildMetadata(result, null))
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void explainRanking(
            ExplainRankingRequest request,
            StreamObserver<ExplainRankingResponse> responseObserver) {
        responseObserver.onNext(
                ExplainRankingResponse.newBuilder()
                        .setExplanation(
                                "ExplainRanking has moved to InsightService. See proto deprecation notice.")
                        .addAllEvidenceIds(Collections.emptyList())
                        .setPrimaryReasonRef(request.getReasonRef())
                        .addAllSupportingReasonRefs(Collections.emptyList())
                        .build());
        responseObserver.onCompleted();
    }

    /**
     * Calls all providers and returns a de-duplicated, stable-ordered list of entity IDs along with
     * candidate-generation metadata (shortfall for surfaces that forbid quality fallback,
     * quality-fallback IDs for surfaces that allow it).
     *
     * <p>When seed entity IDs are supplied, prefer seeded providers (graph_neighbor + semantic)
     * over trending, in that order. graph_neighbor captures explicit used-with relationships;
     * semantic captures meaning-similar substitutes (AWS↔Azure). Trending is a fallback for seeds
     * with no data in either, so Discover never returns an empty list.
     */
    private CandidateGatherResult gatherCandidates(CandidateContext ctx) {
        if (!ctx.seedEntityIds().isEmpty()) {
            Set<String> seen = new LinkedHashSet<>();
            Map<String, LinkedHashSet<String>> candidateReasonKeys = new LinkedHashMap<>();
            for (String preferred : List.of("graph_neighbor", "semantic")) {
                for (CandidateProvider provider : candidateProviders) {
                    if (preferred.equals(provider.name())) {
                        String reasonKey = reasonKeyForProvider(provider.name());
                        for (String candidateId : provider.generateCandidates(ctx)) {
                            if (candidateId == null || candidateId.isBlank()) {
                                continue;
                            }
                            seen.add(candidateId);
                            if (reasonKey != null) {
                                candidateReasonKeys
                                        .computeIfAbsent(candidateId, ignored -> new LinkedHashSet<>())
                                        .add(reasonKey);
                            }
                        }
                    }
                }
            }
            if (!seen.isEmpty()) {
                return new CandidateGatherResult(
                        new ArrayList<>(seen),
                        Set.of(),
                        null,
                        freezeCandidateReasonKeys(candidateReasonKeys));
            }
        }
        Set<String> seen = new LinkedHashSet<>();
        Set<String> fallbackIds = new HashSet<>();
        TrendingCandidateProvider.Shortfall shortfall = null;
        for (CandidateProvider provider : candidateProviders) {
            if (provider instanceof TrendingCandidateProvider trending) {
                TrendingCandidateProvider.Outcome outcome = trending.generateDetailed(ctx);
                seen.addAll(outcome.candidates());
                fallbackIds.addAll(outcome.qualityFallbackIds());
                if (outcome.shortfall() != null) {
                    shortfall = outcome.shortfall();
                }
            } else {
                seen.addAll(provider.generateCandidates(ctx));
            }
        }
        return new CandidateGatherResult(
                new ArrayList<>(seen),
                Collections.unmodifiableSet(fallbackIds),
                shortfall,
                Map.of());
    }

    private static String reasonKeyForProvider(String providerName) {
        return switch (providerName) {
            case "graph_neighbor" -> "graph_neighbor";
            case "semantic" -> "semantic_match";
            default -> null;
        };
    }

    private static Map<String, Set<String>> freezeCandidateReasonKeys(
            Map<String, LinkedHashSet<String>> candidateReasonKeys) {
        if (candidateReasonKeys.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, LinkedHashSet<String>> entry : candidateReasonKeys.entrySet()) {
            frozen.put(
                    entry.getKey(),
                    Collections.unmodifiableSet(new LinkedHashSet<>(entry.getValue())));
        }
        return Collections.unmodifiableMap(frozen);
    }

    private ResponseMetadata buildMetadata(
            RankResult result, TrendingCandidateProvider.Shortfall shortfall) {
        Instant now = Instant.now();
        ResponseMetadata.Builder builder =
                ResponseMetadata.newBuilder()
                        .setGeneratedAt(
                                Timestamp.newBuilder()
                                        .setSeconds(now.getEpochSecond())
                                        .setNanos(now.getNano()))
                        .setRankingPolicyRef(
                                PolicyRef.newBuilder()
                                        .setKey(result.policyVersion())
                                        .setVersionId(result.policyVersion()))
                        .setFeatureSetRef(
                                FeatureRef.newBuilder()
                                        .setKey(result.featureSetVersion())
                                        .setVersionId(result.featureSetVersion()));
        // Surface the actually-used model_id so the UI can show "scored by LightGBM" /
        // "scored by LinearScorer" rather than just the policy version.
        if (result.modelId() != null && !result.modelId().isEmpty()) {
            builder.setModelRef(
                    com.techpulse.proto.registry.ModelRef.newBuilder()
                            .setKey(result.modelId())
                            .setVersionId(result.modelId()));
        }
        if (shortfall != null) {
            builder.setCandidateShortfall(
                    CandidateShortfall.newBuilder()
                            .setActual(shortfall.actual())
                            .setRequested(shortfall.requested())
                            .setSurface(shortfall.surface())
                            .build());
        }
        return builder.build();
    }

    private record CandidateGatherResult(
            List<String> candidates,
            Set<String> qualityFallbackIds,
            TrendingCandidateProvider.Shortfall shortfall,
            Map<String, Set<String>> candidateReasonKeys) {}

    private boolean usesSlotScopedScorer(String surface) {
        return "browser_sidepanel".equals(surface);
    }
}
