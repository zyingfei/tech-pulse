package com.techpulse.recommendation.grpc;

import com.google.protobuf.Timestamp;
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
import com.techpulse.recommendation.ranking.RankingOrchestrator;
import com.techpulse.recommendation.ranking.RankingOrchestrator.RankResult;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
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

        CandidateContext ctx =
                new CandidateContext(
                        request.getQuery(), request.getSeedEntityIdsList(), limit, surface);

        List<String> candidates = gatherCandidates(ctx);
        RankResult result = ranker.rank(candidates, limit, debug, sessionId, surface);

        responseObserver.onNext(
                DiscoverTechnologiesResponse.newBuilder()
                        .addAllRecommendations(result.recommendations())
                        .setMetadata(buildMetadata(result))
                        .build());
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
                        .setMetadata(buildMetadata(result))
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
     * Calls all providers and returns a de-duplicated, stable-ordered list of entity IDs.
     *
     * <p>When seed entity IDs are supplied, the caller is asking "similar to these" — so prefer
     * the graph-neighbor provider and only fall back to other providers when the seed has no
     * adjacency data. Otherwise every discover query returns the same top-by-trend list no matter
     * what you seed with, which is a poor user experience (the frontend gave up without this).
     */
    private List<String> gatherCandidates(CandidateContext ctx) {
        if (!ctx.seedEntityIds().isEmpty()) {
            for (CandidateProvider provider : candidateProviders) {
                if ("graph_neighbor".equals(provider.name())) {
                    List<String> neighbors = provider.generateCandidates(ctx);
                    if (!neighbors.isEmpty()) {
                        return new ArrayList<>(new LinkedHashSet<>(neighbors));
                    }
                    break;
                }
            }
        }
        Set<String> seen = new LinkedHashSet<>();
        for (CandidateProvider provider : candidateProviders) {
            seen.addAll(provider.generateCandidates(ctx));
        }
        return new ArrayList<>(seen);
    }

    private ResponseMetadata buildMetadata(RankResult result) {
        Instant now = Instant.now();
        return ResponseMetadata.newBuilder()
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
                                .setVersionId(result.featureSetVersion()))
                .build();
    }
}
