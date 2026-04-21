package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.GraphSummary;
import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.generated.types.TrendSummary;
import com.techpulse.gateway.generated.types.TrendingNowResult;
import com.techpulse.gateway.generated.types.TrendingTech;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.recommendation.RankCandidatesRequest;
import com.techpulse.proto.recommendation.RankCandidatesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * GraphQL resolver for the {@code trendingNow} query.
 *
 * <p>Delegates ranking to the RecommendationService via {@code RankCandidates} with
 * surface="trending_now". This ensures trending results use the same ranking pipeline (per-feature
 * confidence gating, surface-specific policies) as all other surfaces.
 *
 * <p>Candidate generation still uses catalog search (broad pool), but scoring/ordering is done by
 * the recommendation service rather than local composite weights.
 */
@DgsComponent
public class TrendingNowDatafetcher {
    private final InternalGrpcClients grpcClients;
    private final CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;
    private final TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub;
    private final GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub;
    private final RecommendationServiceGrpc.RecommendationServiceBlockingStub
            recommendationServiceStub;

    @Autowired
    public TrendingNowDatafetcher(InternalGrpcClients grpcClients) {
        this.grpcClients = grpcClients;
        this.catalogServiceStub = null;
        this.trendServiceStub = null;
        this.graphServiceStub = null;
        this.recommendationServiceStub = null;
    }

    TrendingNowDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub,
            TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub,
            GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub,
            RecommendationServiceGrpc.RecommendationServiceBlockingStub recommendationServiceStub) {
        this.grpcClients = null;
        this.catalogServiceStub = catalogServiceStub;
        this.trendServiceStub = trendServiceStub;
        this.graphServiceStub = graphServiceStub;
        this.recommendationServiceStub = recommendationServiceStub;
    }

    // Legacy test constructor — existing tests don't exercise graphSummary hydration.
    TrendingNowDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub,
            TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub,
            RecommendationServiceGrpc.RecommendationServiceBlockingStub recommendationServiceStub) {
        this(catalogServiceStub, trendServiceStub, null, recommendationServiceStub);
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.TrendingNow)
    public TrendingNowResult trendingNow(
            @InputArgument("category") String category, @InputArgument("limit") Integer limit) {
        int effectiveLimit = (limit != null) ? limit : 10;
        RequestContext context =
                RequestContext.newBuilder().setRequestId(UUID.randomUUID().toString()).build();

        // 1. Fetch a broad candidate pool from the catalog.
        int candidateLimit = Math.max(effectiveLimit * 5, 500);
        SearchEntitiesRequest.Builder searchBuilder =
                SearchEntitiesRequest.newBuilder()
                        .setQuery("")
                        .setLimit(candidateLimit)
                        .setContext(context);
        SearchEntitiesResponse searchResponse =
                getCatalogStub().searchEntities(searchBuilder.build());

        // Dedup by canonical name — keep highest quality_score per name.
        List<SearchHit> candidates =
                searchResponse.getResultsList().stream()
                        .collect(
                                Collectors.toMap(
                                        hit ->
                                                hit.getEntity()
                                                        .getCanonicalName()
                                                        .toLowerCase(java.util.Locale.ROOT),
                                        Function.identity(),
                                        (a, b) ->
                                                a.getEntity().getQualityScore()
                                                                >= b.getEntity().getQualityScore()
                                                        ? a
                                                        : b))
                        .values()
                        .stream()
                        .toList();

        // 2. Apply category filter if provided.
        if (category != null && !category.isEmpty()) {
            candidates =
                    candidates.stream()
                            .filter(
                                    hit -> {
                                        Entity e = hit.getEntity();
                                        String catKey =
                                                e.getCategoryRef().getKey().isEmpty()
                                                        ? e.getCategory()
                                                        : e.getCategoryRef().getKey();
                                        return category.equals(catKey);
                                    })
                            .toList();
        }

        if (candidates.isEmpty()) {
            TrendingNowResult result = new TrendingNowResult();
            result.setItems(List.of());
            result.setSchemaVersion(buildSchemaVersion());
            return result;
        }

        // 3. Delegate ranking to RecommendationService with surface="trending_now".
        List<String> entityIds = candidates.stream().map(hit -> hit.getEntity().getId()).toList();
        Map<String, Entity> entitiesById =
                candidates.stream()
                        .collect(
                                Collectors.toMap(
                                        hit -> hit.getEntity().getId(),
                                        SearchHit::getEntity,
                                        (a, b) -> a));

        RankCandidatesResponse rankResponse =
                getRecommendationStub()
                        .rankCandidates(
                                RankCandidatesRequest.newBuilder()
                                        .addAllEntityIds(entityIds)
                                        .setSurface("trending_now")
                                        .setContext(context)
                                        .build());

        // 4. Take top N ranked results and hydrate with trend data.
        List<Recommendation> ranked = rankResponse.getRankedResultsList();
        List<String> topIds =
                ranked.stream().limit(effectiveLimit).map(Recommendation::getEntityId).toList();

        Map<String, com.techpulse.proto.trend.TrendSummary> trendById = Map.of();
        Map<String, com.techpulse.proto.graph.GraphSummary> graphById = new HashMap<>();
        if (!topIds.isEmpty()) {
            BatchGetTrendSummaryResponse trendResponse =
                    getTrendStub()
                            .batchGetTrendSummary(
                                    BatchGetTrendSummaryRequest.newBuilder()
                                            .addAllEntityIds(topIds)
                                            .setContext(context)
                                            .build());
            trendById =
                    trendResponse.getSummariesList().stream()
                            .collect(
                                    Collectors.toMap(
                                            com.techpulse.proto.trend.TrendSummary::getEntityId,
                                            Function.identity(),
                                            (a, b) -> a));

            // Also batch-fetch graph summaries so the nested Technology.graphSummary
            // (pagerank, community) is populated — it was null on trending before.
            GraphServiceGrpc.GraphServiceBlockingStub graphStub = getGraphStub();
            if (graphStub != null) {
                try {
                    BatchGetGraphSummaryResponse graphResponse =
                            graphStub.batchGetGraphSummary(
                                    BatchGetGraphSummaryRequest.newBuilder()
                                            .addAllEntityIds(topIds)
                                            .setContext(context)
                                            .build());
                    for (com.techpulse.proto.graph.GraphSummary s :
                            graphResponse.getSummariesList()) {
                        graphById.put(s.getEntityId(), s);
                    }
                } catch (Exception ignore) {
                    // Graph service unavailable — leave graphSummary null rather than break
                    // trending.
                }
            }
        }

        // 5. Build response with 1-based ranks from recommendation service ordering.
        List<TrendingTech> items = new ArrayList<>();
        int rank = 1;
        for (Recommendation rec : ranked) {
            if (rank > effectiveLimit) break;

            Entity entity = entitiesById.get(rec.getEntityId());
            if (entity == null) continue;

            Technology tech = mapEntity(entity);
            TrendSummary gqlTrend = mapTrendSummary(trendById.get(rec.getEntityId()));
            tech.setTrendSummary(gqlTrend);
            com.techpulse.proto.graph.GraphSummary graphProto = graphById.get(rec.getEntityId());
            if (graphProto != null) {
                tech.setGraphSummary(mapGraphSummary(graphProto));
            }

            TrendingTech tt = new TrendingTech();
            tt.setTechnology(tech);
            tt.setTrendSummary(gqlTrend);
            tt.setRank(rank);
            items.add(tt);
            rank++;
        }

        TrendingNowResult result = new TrendingNowResult();
        result.setItems(items);
        result.setSchemaVersion(buildSchemaVersion());
        return result;
    }

    private CatalogServiceGrpc.CatalogServiceBlockingStub getCatalogStub() {
        return grpcClients != null ? grpcClients.getCatalogServiceStub() : catalogServiceStub;
    }

    private TrendServiceGrpc.TrendServiceBlockingStub getTrendStub() {
        return grpcClients != null ? grpcClients.getTrendServiceStub() : trendServiceStub;
    }

    private GraphServiceGrpc.GraphServiceBlockingStub getGraphStub() {
        return grpcClients != null ? grpcClients.getGraphServiceStub() : graphServiceStub;
    }

    private RecommendationServiceGrpc.RecommendationServiceBlockingStub getRecommendationStub() {
        return grpcClients != null
                ? grpcClients.getRecommendationServiceStub()
                : recommendationServiceStub;
    }

    private static GraphSummary mapGraphSummary(com.techpulse.proto.graph.GraphSummary src) {
        GraphSummary out = new GraphSummary();
        out.setPagerank((double) src.getPagerank());
        out.setBridgeScore((double) src.getBridgeScore());
        out.setCommunityId(src.getCommunityId());
        out.setRelatedCount(src.getRelatedCount());
        return out;
    }

    private static Technology mapEntity(Entity entity) {
        Technology tech = new Technology();
        tech.setId(entity.getId());
        tech.setName(entity.getCanonicalName());
        tech.setCanonicalName(
                entity.getCanonicalName().isEmpty() ? entity.getId() : entity.getCanonicalName());
        tech.setAliases(entity.getAliasesList());
        tech.setCategory(
                entity.getCategoryRef().getKey().isEmpty()
                        ? entity.getCategory()
                        : entity.getCategoryRef().getKey());
        tech.setMaturity(
                entity.getMaturityRef().getKey().isEmpty()
                        ? entity.getMaturity()
                        : entity.getMaturityRef().getKey());
        tech.setQualityScore((double) entity.getQualityScore());
        tech.setDescription(entity.getDescription());
        tech.setHomepageUrl(entity.getHomepageUrl());
        tech.setRepositoryUrl(entity.getRepositoryUrl());
        return tech;
    }

    private static TrendSummary mapTrendSummary(com.techpulse.proto.trend.TrendSummary protoTrend) {
        TrendSummary ts = new TrendSummary();
        if (protoTrend != null) {
            ts.setMomentumScore((double) protoTrend.getMomentumScore());
            ts.setBreakoutScore((double) protoTrend.getBreakoutScore());
            ts.setFreshnessScore((double) protoTrend.getFreshnessScore());
            ts.setGrowthScore((double) protoTrend.getGrowthScore());
        }
        return ts;
    }

    private static SchemaVersion buildSchemaVersion() {
        SchemaVersion sv = new SchemaVersion();
        sv.setVersion("v1");
        sv.setActiveFeatureSet("v1");
        sv.setActiveTaxonomyVersion("default");
        return sv;
    }
}
