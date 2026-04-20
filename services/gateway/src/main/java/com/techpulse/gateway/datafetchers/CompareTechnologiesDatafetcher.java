package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.CompareTechnologiesResult;
import com.techpulse.gateway.generated.types.GraphSummary;
import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.generated.types.TrendSummary;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class CompareTechnologiesDatafetcher {
    private final InternalGrpcClients grpcClients;
    private final CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;
    private final TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub;
    private final GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub;
    private final RequestContextFactory contextFactory;

    @Autowired
    public CompareTechnologiesDatafetcher(
            InternalGrpcClients grpcClients, RequestContextFactory contextFactory) {
        this.grpcClients = grpcClients;
        this.catalogServiceStub = null;
        this.trendServiceStub = null;
        this.graphServiceStub = null;
        this.contextFactory = contextFactory;
    }

    CompareTechnologiesDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub,
            TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub,
            GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub) {
        this.grpcClients = null;
        this.catalogServiceStub = catalogServiceStub;
        this.trendServiceStub = trendServiceStub;
        this.graphServiceStub = graphServiceStub;
        this.contextFactory = null;
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.CompareTechnologies)
    public CompareTechnologiesResult compareTechnologies(@InputArgument("ids") List<String> ids) {
        List<String> uniqueIds = dedupePreservingOrder(ids);

        RequestContext context =
                contextFactory != null
                        ? contextFactory.create()
                        : RequestContext.newBuilder()
                                .setRequestId(UUID.randomUUID().toString())
                                .build();

        CompareTechnologiesResult result = new CompareTechnologiesResult();
        result.setSchemaVersion(
                contextFactory != null ? contextFactory.schemaVersion() : buildSchemaVersion());

        if (uniqueIds.isEmpty()) {
            result.setItems(List.of());
            result.setMissingIds(List.of());
            return result;
        }

        CatalogServiceGrpc.CatalogServiceBlockingStub catalog =
                grpcClients != null ? grpcClients.getCatalogServiceStub() : catalogServiceStub;
        BatchEntityResponse entityResponse =
                catalog.batchGetEntities(
                        BatchGetEntitiesRequest.newBuilder()
                                .addAllIds(uniqueIds)
                                .setContext(context)
                                .build());

        Map<String, Entity> entitiesById = new HashMap<>();
        for (Entity entity : entityResponse.getEntitiesList()) {
            entitiesById.put(entity.getId(), entity);
        }

        List<String> presentIds = new ArrayList<>();
        for (String id : uniqueIds) {
            if (entitiesById.containsKey(id)) {
                presentIds.add(id);
            }
        }

        Map<String, com.techpulse.proto.trend.TrendSummary> trendByEntity = new HashMap<>();
        Map<String, com.techpulse.proto.graph.GraphSummary> graphByEntity = new HashMap<>();
        if (!presentIds.isEmpty()) {
            TrendServiceGrpc.TrendServiceBlockingStub trend =
                    grpcClients != null ? grpcClients.getTrendServiceStub() : trendServiceStub;
            BatchGetTrendSummaryResponse trendResponse =
                    trend.batchGetTrendSummary(
                            BatchGetTrendSummaryRequest.newBuilder()
                                    .addAllEntityIds(presentIds)
                                    .setContext(context)
                                    .build());
            for (com.techpulse.proto.trend.TrendSummary summary :
                    trendResponse.getSummariesList()) {
                trendByEntity.put(summary.getEntityId(), summary);
            }

            GraphServiceGrpc.GraphServiceBlockingStub graph =
                    grpcClients != null ? grpcClients.getGraphServiceStub() : graphServiceStub;
            BatchGetGraphSummaryResponse graphResponse =
                    graph.batchGetGraphSummary(
                            BatchGetGraphSummaryRequest.newBuilder()
                                    .addAllEntityIds(presentIds)
                                    .setContext(context)
                                    .build());
            for (com.techpulse.proto.graph.GraphSummary summary :
                    graphResponse.getSummariesList()) {
                graphByEntity.put(summary.getEntityId(), summary);
            }
        }

        List<Technology> items = new ArrayList<>(presentIds.size());
        for (String id : presentIds) {
            Entity entity = entitiesById.get(id);
            Technology tech = mapEntity(entity);
            com.techpulse.proto.trend.TrendSummary trendProto = trendByEntity.get(id);
            if (trendProto != null) {
                tech.setTrendSummary(mapTrend(trendProto));
            }
            com.techpulse.proto.graph.GraphSummary graphProto = graphByEntity.get(id);
            if (graphProto != null) {
                tech.setGraphSummary(mapGraph(graphProto));
            }
            items.add(tech);
        }

        List<String> missingIds = new ArrayList<>(entityResponse.getMissingIdsList());
        for (String id : uniqueIds) {
            if (!entitiesById.containsKey(id) && !missingIds.contains(id)) {
                missingIds.add(id);
            }
        }

        result.setItems(items);
        result.setMissingIds(missingIds);
        return result;
    }

    private static List<String> dedupePreservingOrder(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isEmpty()) {
                seen.add(id);
            }
        }
        return new ArrayList<>(seen);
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

    private static SchemaVersion buildSchemaVersion() {
        SchemaVersion sv = new SchemaVersion();
        sv.setVersion("v1");
        sv.setActiveFeatureSet("v1");
        sv.setActiveTaxonomyVersion("taxonomy:v1");
        return sv;
    }
}
