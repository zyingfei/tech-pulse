package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.RelatedTech;
import com.techpulse.gateway.generated.types.RelatedTechResult;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.Adjacency;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class GetRelatedTechnologiesDatafetcher {

    private final InternalGrpcClients grpcClients;
    private final RequestContextFactory contextFactory;

    @Autowired
    public GetRelatedTechnologiesDatafetcher(
            InternalGrpcClients grpcClients, RequestContextFactory contextFactory) {
        this.grpcClients = grpcClients;
        this.contextFactory = contextFactory;
    }

    @DgsData(
            parentType = DgsConstants.QUERY_TYPE,
            field = DgsConstants.QUERY.GetRelatedTechnologies)
    public RelatedTechResult getRelatedTechnologies(
            @InputArgument("entityId") String entityId, @InputArgument("first") Integer first) {

        int limit = (first != null) ? first : 10;

        RequestContext context = contextFactory.create();

        GetRelatedTechnologiesResponse response =
                grpcClients
                        .getGraphServiceStub()
                        .getRelatedTechnologies(
                                GetRelatedTechnologiesRequest.newBuilder()
                                        .setEntityId(entityId != null ? entityId : "")
                                        .setLimit(limit)
                                        .setContext(context)
                                        .build());

        List<Adjacency> adjacencies = response.getRelatedList();

        // Collect to_entity_ids for batch catalog hydration
        List<String> toEntityIds = new ArrayList<>();
        for (Adjacency adjacency : adjacencies) {
            toEntityIds.add(adjacency.getToEntityId());
        }

        Map<String, Entity> entitiesById = new HashMap<>();
        if (!toEntityIds.isEmpty()) {
            BatchEntityResponse entityResponse =
                    grpcClients
                            .getCatalogServiceStub()
                            .batchGetEntities(
                                    BatchGetEntitiesRequest.newBuilder()
                                            .addAllIds(toEntityIds)
                                            .setContext(context)
                                            .build());
            for (Entity entity : entityResponse.getEntitiesList()) {
                entitiesById.put(entity.getId(), entity);
            }
        }

        List<RelatedTech> items = new ArrayList<>(adjacencies.size());
        for (Adjacency adjacency : adjacencies) {
            String toId = adjacency.getToEntityId();
            Entity entity = entitiesById.get(toId);

            Technology technology = entity != null ? mapEntity(entity) : stubTechnology(toId);

            String relationType = adjacency.getRelationRef().getKey();
            if (relationType.isEmpty()) {
                relationType = adjacency.getRelationType();
            }

            RelatedTech relatedTech = new RelatedTech();
            relatedTech.setTechnology(technology);
            relatedTech.setRelationType(relationType);
            relatedTech.setStrength(adjacency.getWeight());
            items.add(relatedTech);
        }

        RelatedTechResult result = new RelatedTechResult();
        result.setItems(items);
        result.setSchemaVersion(contextFactory.schemaVersion());
        return result;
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

    private static Technology stubTechnology(String entityId) {
        Technology tech = new Technology();
        tech.setId(entityId);
        tech.setName(entityId);
        tech.setCanonicalName(entityId);
        tech.setAliases(List.of());
        return tech;
    }
}
