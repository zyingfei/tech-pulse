package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.DiscoveryMetadata;
import com.techpulse.gateway.generated.types.DiscoveryResult;
import com.techpulse.gateway.generated.types.Explanation;
import com.techpulse.gateway.generated.types.FeatureValue;
import com.techpulse.gateway.generated.types.GraphSummary;
import com.techpulse.gateway.generated.types.RankingDebugInfo;
import com.techpulse.gateway.generated.types.RecommendedTech;
import com.techpulse.gateway.generated.types.ScoreComponent;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.generated.types.TrendSummary;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.ranking.CrossEncoderReranker;
import com.techpulse.gateway.ranking.CrossEncoderReranker.Hit;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.insight.BatchExplainRecommendationRequest;
import com.techpulse.proto.insight.BatchExplainRecommendationResponse;
import com.techpulse.proto.insight.ExplainRecommendationRequest;
import com.techpulse.proto.insight.StructuredExplanation;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.registry.ReasonRef;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;

import org.springframework.beans.factory.annotation.Autowired;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@DgsComponent
public class DiscoverTechnologiesDatafetcher {

    private final CrossEncoderReranker reranker;
    private final InternalGrpcClients grpcClients;
    private final RequestContextFactory contextFactory;

    @Autowired
    public DiscoverTechnologiesDatafetcher(
            InternalGrpcClients grpcClients,
            RequestContextFactory contextFactory,
            CrossEncoderReranker reranker) {
        this.reranker = reranker;
        this.grpcClients = grpcClients;
        this.contextFactory = contextFactory;
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.DiscoverTechnologies)
    public DiscoveryResult discoverTechnologies(@InputArgument("input") Map<String, Object> input) {
        String query = "";
        List<String> seedIds = List.of();
        int limit = 10;
        boolean debug = false;
        boolean includeExplanation = false;
        String visitorId = "";
        String sessionId = "";

        String surface = "";
        String scorerOverride = "";
        boolean includeShadow = false;

        if (input != null) {
            if (input.get("query") instanceof String q) query = q;
            if (input.get("entityIds") instanceof List<?> ids)
                seedIds = ids.stream().map(Object::toString).toList();
            if (input.get("limit") instanceof Number l) limit = l.intValue();
            if (input.get("debug") instanceof Boolean d) debug = d;
            if (input.get("includeExplanation") instanceof Boolean e) includeExplanation = e;
            if (input.get("visitorId") instanceof String v) visitorId = v;
            if (input.get("sessionId") instanceof String s) sessionId = s;
            if (input.get("surface") instanceof String sf) surface = sf;
            if (input.get("scorer") instanceof String sc) scorerOverride = sc;
            if (input.get("includeShadow") instanceof Boolean inc) includeShadow = inc;
        }

        boolean rerank =
                input != null
                        && Boolean.TRUE.equals(input.get("rerank"))
                        && !includeShadow
                        && (scorerOverride.isBlank() || "active".equals(scorerOverride))
                        && reranker.eligible(query, limit);
        RequestContext context =
                contextFactory.create().toBuilder()
                        .setVisitorId(visitorId)
                        .setSessionId(sessionId)
                        .setDebug(debug)
                        .build();

        DiscoverTechnologiesResponse response =
                grpcClients
                        .getRecommendationServiceStub()
                        .discoverTechnologies(
                                DiscoverTechnologiesRequest.newBuilder()
                                        .setQuery(query)
                                        .addAllSeedEntityIds(seedIds)
                                        .setLimit(rerank ? CrossEncoderReranker.WINDOW : limit)
                                        .setSurface(surface)
                                        .setScorerOverride(scorerOverride)
                                        .setIncludeShadow(includeShadow)
                                        .setContext(context)
                                        .build());

        List<Recommendation> recommendations = response.getRecommendationsList();
        List<String> entityIds = recommendations.stream().map(Recommendation::getEntityId).toList();

        // The model needs names only. Hydrate expensive signals for the selected page.
        List<Hit<Recommendation>> ranked = List.of();
        Map<String, Entity> entitiesById = new HashMap<>();
        Map<String, com.techpulse.proto.trend.TrendSummary> trendById = new HashMap<>();
        Map<String, com.techpulse.proto.graph.GraphSummary> graphById = new HashMap<>();

        if (!entityIds.isEmpty()) {
            BatchEntityResponse entityResponse =
                    grpcClients
                            .getCatalogServiceStub()
                            .batchGetEntities(
                                    BatchGetEntitiesRequest.newBuilder()
                                            .addAllIds(entityIds)
                                            .setContext(context)
                                            .build());
            for (Entity e : entityResponse.getEntitiesList()) {
                entitiesById.put(e.getId(), e);
            }

            if (rerank) {
                ranked =
                        reranker.top(
                                query,
                                recommendations,
                                rec -> {
                                    Entity entity = entitiesById.get(rec.getEntityId());
                                    if (entity == null) return "";
                                    return entity.getCanonicalName().isBlank()
                                            ? entity.getName()
                                            : entity.getCanonicalName();
                                },
                                limit);
                recommendations = ranked.stream().map(Hit::item).toList();
                entityIds = recommendations.stream().map(Recommendation::getEntityId).toList();
            }

            TrendServiceGrpc.TrendServiceBlockingStub trend = grpcClients.getTrendServiceStub();
            BatchGetTrendSummaryResponse trendResp =
                    trend.batchGetTrendSummary(
                            BatchGetTrendSummaryRequest.newBuilder()
                                    .addAllEntityIds(entityIds)
                                    .setContext(context)
                                    .build());
            for (com.techpulse.proto.trend.TrendSummary ts : trendResp.getSummariesList()) {
                trendById.put(ts.getEntityId(), ts);
            }

            GraphServiceGrpc.GraphServiceBlockingStub graph = grpcClients.getGraphServiceStub();
            BatchGetGraphSummaryResponse graphResp =
                    graph.batchGetGraphSummary(
                            BatchGetGraphSummaryRequest.newBuilder()
                                    .addAllEntityIds(entityIds)
                                    .setContext(context)
                                    .build());
            for (com.techpulse.proto.graph.GraphSummary gs : graphResp.getSummariesList()) {
                graphById.put(gs.getEntityId(), gs);
            }
        }

        boolean debugFlag = debug;
        List<RecommendedTech> items =
                recommendations.stream()
                        .map(
                                rec ->
                                        toRecommendedTech(
                                                rec,
                                                entitiesById.get(rec.getEntityId()),
                                                trendById.get(rec.getEntityId()),
                                                graphById.get(rec.getEntityId()),
                                                debugFlag))
                        .toList();

        for (int i = 0; i < ranked.size(); i++) {
            items.get(i).setRank(i + 1);
            items.get(i).setRerankScore(ranked.get(i).score());
        }

        if (includeExplanation && !recommendations.isEmpty()) {
            BatchExplainRecommendationRequest.Builder batchBuilder =
                    BatchExplainRecommendationRequest.newBuilder().setRequestContext(context);
            for (Recommendation rec : recommendations) {
                ReasonRef reasonRef =
                        rec.getReasonRefsList().isEmpty()
                                ? ReasonRef.getDefaultInstance()
                                : rec.getReasonRefsList().get(0);
                batchBuilder.addItems(
                        ExplainRecommendationRequest.newBuilder()
                                .setEntityId(rec.getEntityId())
                                .setReasonRef(reasonRef)
                                .setRequestContext(context)
                                .build());
            }
            BatchExplainRecommendationResponse explainResponse =
                    grpcClients
                            .getInsightServiceStub()
                            .batchExplainRecommendation(batchBuilder.build());
            Map<String, StructuredExplanation> explanations = explainResponse.getExplanationsMap();
            List<RecommendedTech> itemsWithExplanation = new ArrayList<>(items);
            for (int i = 0; i < itemsWithExplanation.size(); i++) {
                RecommendedTech item = itemsWithExplanation.get(i);
                String eid = recommendations.get(i).getEntityId();
                StructuredExplanation explanation = explanations.get(eid);
                if (explanation != null) {
                    item.setExplanation(mapExplanation(explanation));
                }
            }
            items = itemsWithExplanation;
        }

        com.techpulse.proto.common.ResponseMetadata responseMeta = response.getMetadata();
        DiscoveryMetadata metadata = toDiscoveryMetadata(responseMeta);

        DiscoveryResult result = new DiscoveryResult();
        result.setItems(items);
        result.setMetadata(metadata);

        // When the caller asked for a shadow ranking, map the alternate
        // scorer's recommendations onto the response so the UI can render
        // both lists. Entities on the shadow list are the same as items
        // (same candidate pool), so we can re-use the already-fetched
        // entity/trend/graph maps — no extra RPC fan-out.
        if (includeShadow && response.getShadowRecommendationsCount() > 0) {
            List<RecommendedTech> shadowItems =
                    new ArrayList<>(response.getShadowRecommendationsCount());
            for (Recommendation rec : response.getShadowRecommendationsList()) {
                shadowItems.add(
                        toRecommendedTech(
                                rec,
                                entitiesById.get(rec.getEntityId()),
                                trendById.get(rec.getEntityId()),
                                graphById.get(rec.getEntityId()),
                                debugFlag));
            }
            result.setShadowItems(shadowItems);
            result.setShadowMetadata(toDiscoveryMetadata(response.getShadowMetadata()));
        }

        return result;
    }

    private static DiscoveryMetadata toDiscoveryMetadata(
            com.techpulse.proto.common.ResponseMetadata meta) {
        DiscoveryMetadata out = new DiscoveryMetadata();
        out.setRequestId(meta.getRequestId());
        out.setRankingPolicyVersion(meta.getRankingPolicyRef().getVersionId());
        out.setFeatureSetVersion(meta.getFeatureSetRef().getVersionId());
        // model_ref is set by the recommendation service with the actually-used
        // model_id (LinearScorer / engagement-lgbm-v1 / ...); empty key means
        // the response pre-dates the shadow-aware code path.
        String modelId = meta.getModelRef().getKey();
        out.setModelVersion(modelId == null || modelId.isEmpty() ? null : modelId);
        out.setGeneratedAt(OffsetDateTime.now());
        return out;
    }

    private static RecommendedTech toRecommendedTech(
            Recommendation rec,
            Entity entity,
            com.techpulse.proto.trend.TrendSummary trend,
            com.techpulse.proto.graph.GraphSummary graph,
            boolean debug) {

        Technology tech = entity != null ? mapEntity(entity) : stubTechnology(rec.getEntityId());
        if (trend != null) tech.setTrendSummary(mapTrend(trend));
        if (graph != null) tech.setGraphSummary(mapGraph(graph));

        List<String> reasonCodes =
                !rec.getReasonRefsList().isEmpty()
                        ? rec.getReasonRefsList().stream().map(r -> r.getKey()).toList()
                        : List.of(rec.getReason());

        RecommendedTech item = new RecommendedTech();
        item.setTechnology(tech);
        item.setScore(rec.getScore());
        item.setRank(rec.getRank());
        item.setReasonCodes(reasonCodes);

        if (debug) {
            List<FeatureValue> featureValues =
                    rec.getFeatureValuesList().stream()
                            .map(
                                    fv -> {
                                        FeatureValue out = new FeatureValue();
                                        out.setName(fv.getFeatureRef().getKey());
                                        out.setValue(fv.getValue());
                                        return out;
                                    })
                            .toList();
            List<ScoreComponent> scoreBreakdown =
                    rec.getFeatureValuesList().stream()
                            .map(
                                    fv -> {
                                        ScoreComponent sc = new ScoreComponent();
                                        sc.setName(fv.getFeatureRef().getKey());
                                        sc.setWeight(fv.getWeight());
                                        sc.setContribution(fv.getContribution());
                                        return sc;
                                    })
                            .toList();
            RankingDebugInfo debugInfo = new RankingDebugInfo();
            debugInfo.setCandidateSources(List.of());
            debugInfo.setFeatureValues(featureValues);
            debugInfo.setScoreBreakdown(scoreBreakdown);
            item.setDebug(debugInfo);
        }

        return item;
    }

    private static Technology stubTechnology(String entityId) {
        Technology tech = new Technology();
        tech.setId(entityId);
        tech.setName(entityId);
        tech.setCanonicalName(entityId);
        tech.setAliases(List.of());
        return tech;
    }

    private static Technology mapEntity(Entity entity) {
        Technology tech = new Technology();
        tech.setId(entity.getId());
        String canonical =
                entity.getCanonicalName().isEmpty() ? entity.getName() : entity.getCanonicalName();
        tech.setName(canonical.isEmpty() ? entity.getId() : canonical);
        tech.setCanonicalName(canonical.isEmpty() ? entity.getId() : canonical);
        tech.setAliases(entity.getAliasesList());
        tech.setCategory(
                entity.getCategoryRef().getKey().isEmpty()
                        ? entity.getCategory()
                        : entity.getCategoryRef().getKey());
        tech.setMaturity(
                entity.getMaturityRef().getKey().isEmpty()
                        ? entity.getMaturity()
                        : entity.getMaturityRef().getKey());
        tech.setDescription(entity.getDescription());
        tech.setHomepageUrl(entity.getHomepageUrl());
        tech.setRepositoryUrl(entity.getRepositoryUrl());
        tech.setQualityScore((double) entity.getQualityScore());
        return tech;
    }

    private static TrendSummary mapTrend(com.techpulse.proto.trend.TrendSummary src) {
        TrendSummary out = new TrendSummary();
        out.setBreakoutScore((double) src.getBreakoutScore());
        out.setMomentumScore((double) src.getMomentumScore());
        out.setFreshnessScore((double) src.getFreshnessScore());
        out.setGrowthScore((double) src.getGrowthScore());
        return out;
    }

    private static GraphSummary mapGraph(com.techpulse.proto.graph.GraphSummary src) {
        GraphSummary out = new GraphSummary();
        out.setPagerank((double) src.getPagerank());
        out.setBridgeScore((double) src.getBridgeScore());
        out.setCommunityId(src.getCommunityId());
        out.setRelatedCount(src.getRelatedCount());
        return out;
    }

    private static Explanation mapExplanation(StructuredExplanation src) {
        Explanation out = new Explanation();
        out.setSummary(src.getSummary());
        out.setBullets(src.getBulletsList());
        out.setEvidence(List.of());
        return out;
    }
}
