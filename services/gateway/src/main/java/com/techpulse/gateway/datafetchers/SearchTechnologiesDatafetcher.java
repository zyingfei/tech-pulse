package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.GraphSummary;
import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.generated.types.TechnologyHit;
import com.techpulse.gateway.generated.types.TechnologySearchResult;
import com.techpulse.gateway.generated.types.TrendSummary;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.ranking.CrossEncoderReranker;
import com.techpulse.gateway.ranking.CrossEncoderReranker.Hit;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class SearchTechnologiesDatafetcher {
    private final CrossEncoderReranker reranker;
    private final InternalGrpcClients grpcClients;
    private final CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;
    private final TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub;
    private final GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub;
    private final RequestContextFactory contextFactory;

    @Autowired
    public SearchTechnologiesDatafetcher(
            InternalGrpcClients grpcClients,
            RequestContextFactory contextFactory,
            CrossEncoderReranker reranker) {
        this.reranker = reranker;
        this.grpcClients = grpcClients;
        this.catalogServiceStub = null;
        this.trendServiceStub = null;
        this.graphServiceStub = null;
        this.contextFactory = contextFactory;
    }

    SearchTechnologiesDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub,
            TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub,
            GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub) {
        this.reranker = null;
        this.grpcClients = null;
        this.catalogServiceStub = catalogServiceStub;
        this.trendServiceStub = trendServiceStub;
        this.graphServiceStub = graphServiceStub;
        this.contextFactory = null;
    }

    // Legacy test constructor — keep for existing tests that don't exercise trend/graph hydration.
    SearchTechnologiesDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub) {
        this(catalogServiceStub, null, null);
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.SearchTechnologies)
    public TechnologySearchResult searchTechnologies(
            @InputArgument("query") String query,
            @InputArgument("limit") Integer limit,
            @InputArgument("rerank") Boolean rerank) {
        int effectiveLimit = (limit != null) ? limit : 10;
        boolean enabled =
                Boolean.TRUE.equals(rerank)
                        && reranker != null
                        && reranker.eligible(query, effectiveLimit);
        RequestContext context =
                contextFactory != null
                        ? contextFactory.create()
                        : RequestContext.newBuilder()
                                .setRequestId(UUID.randomUUID().toString())
                                .build();
        SearchEntitiesRequest request =
                SearchEntitiesRequest.newBuilder()
                        .setQuery(query)
                        .setLimit(enabled ? CrossEncoderReranker.WINDOW : effectiveLimit)
                        .setIncludeSemantic(Boolean.TRUE.equals(rerank))
                        .setContext(context)
                        .build();

        CatalogServiceGrpc.CatalogServiceBlockingStub stub =
                grpcClients != null ? grpcClients.getCatalogServiceStub() : catalogServiceStub;
        SearchEntitiesResponse response = stub.searchEntities(request);

        List<SearchHit> selected = response.getResultsList();
        List<Hit<SearchHit>> ranked = List.of();
        if (enabled) {
            // Preserve exact ID/name and alias lookups.
            if (selected.stream().anyMatch(hit -> hit.getLexicalScore() >= 0.9f)) {
                selected = selected.stream().limit(effectiveLimit).toList();
            } else {
                // For "X alternative" the catalog asks for what X does, not for X.
                String question =
                        reranker.eligible(response.getRerankQuery(), effectiveLimit)
                                ? response.getRerankQuery()
                                : query;
                ranked =
                        reranker.blend(
                                question,
                                selected,
                                hit ->
                                        CrossEncoderReranker.describe(
                                                hit.getEntity().getCanonicalName(),
                                                hit.getEntity().getDescription()),
                                SearchHit::getRetrievalScore,
                                effectiveLimit);
                selected = ranked.stream().map(Hit::item).toList();
            }
        }

        // Batch-hydrate trend + graph summaries so the GraphQL Technology objects
        // surface momentumScore / pagerank / etc.  Without this, the nested
        // trendSummary and graphSummary fields come back null even though the
        // data is populated in entity_feature / tech_graph_feature.
        List<String> resultIds = selected.stream().map(h -> h.getEntity().getId()).toList();
        Map<String, com.techpulse.proto.trend.TrendSummary> trendByEntity = new HashMap<>();
        Map<String, com.techpulse.proto.graph.GraphSummary> graphByEntity = new HashMap<>();
        if (!resultIds.isEmpty()) {
            TrendServiceGrpc.TrendServiceBlockingStub trend =
                    grpcClients != null ? grpcClients.getTrendServiceStub() : trendServiceStub;
            if (trend != null) {
                try {
                    BatchGetTrendSummaryResponse trendResp =
                            trend.batchGetTrendSummary(
                                    BatchGetTrendSummaryRequest.newBuilder()
                                            .addAllEntityIds(resultIds)
                                            .setContext(context)
                                            .build());
                    for (com.techpulse.proto.trend.TrendSummary s : trendResp.getSummariesList()) {
                        trendByEntity.put(s.getEntityId(), s);
                    }
                } catch (Exception ignore) {
                    // Trend service unavailable — leave trendSummary null rather than fail search.
                }
            }
            GraphServiceGrpc.GraphServiceBlockingStub graph =
                    grpcClients != null ? grpcClients.getGraphServiceStub() : graphServiceStub;
            if (graph != null) {
                try {
                    BatchGetGraphSummaryResponse graphResp =
                            graph.batchGetGraphSummary(
                                    BatchGetGraphSummaryRequest.newBuilder()
                                            .addAllEntityIds(resultIds)
                                            .setContext(context)
                                            .build());
                    for (com.techpulse.proto.graph.GraphSummary s : graphResp.getSummariesList()) {
                        graphByEntity.put(s.getEntityId(), s);
                    }
                } catch (Exception ignore) {
                    // Graph service unavailable — leave graphSummary null.
                }
            }
        }

        List<TechnologyHit> hits = new ArrayList<>(selected.size());
        for (SearchHit searchHit : selected) {
            Entity entity = searchHit.getEntity();
            TechnologyHit hit = new TechnologyHit();
            Technology tech = new Technology();
            tech.setId(entity.getId());
            tech.setName(entity.getCanonicalName());
            tech.setCanonicalName(
                    entity.getCanonicalName().isEmpty()
                            ? entity.getId()
                            : entity.getCanonicalName());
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
            com.techpulse.proto.trend.TrendSummary trendProto = trendByEntity.get(entity.getId());
            if (trendProto != null) {
                tech.setTrendSummary(mapTrend(trendProto));
            }
            com.techpulse.proto.graph.GraphSummary graphProto = graphByEntity.get(entity.getId());
            if (graphProto != null) {
                tech.setGraphSummary(mapGraph(graphProto));
            }
            hit.setTechnology(tech);
            if (!ranked.isEmpty()) hit.setRerankScore(ranked.get(hits.size()).score());
            hit.setLexicalScore((double) searchHit.getLexicalScore());
            hit.setSemanticScore((double) searchHit.getSemanticScore());
            hit.setMatchedAliases(searchHit.getMatchedAliasesList());
            hits.add(hit);
        }

        TechnologySearchResult result = new TechnologySearchResult();
        result.setItems(hits);
        result.setTotalCount(response.getTotalCount());

        result.setSchemaVersion(
                contextFactory != null ? contextFactory.schemaVersion() : defaultSchemaVersion());

        return result;
    }

    private static SchemaVersion defaultSchemaVersion() {
        SchemaVersion sv = new SchemaVersion();
        sv.setVersion("v1");
        sv.setActiveFeatureSet("v1");
        sv.setActiveTaxonomyVersion("taxonomy:v1");
        return sv;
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
}
