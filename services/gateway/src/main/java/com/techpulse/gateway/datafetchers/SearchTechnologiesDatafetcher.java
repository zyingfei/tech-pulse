package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.generated.types.TechnologyHit;
import com.techpulse.gateway.generated.types.TechnologySearchResult;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class SearchTechnologiesDatafetcher {
    private final InternalGrpcClients grpcClients;
    private final CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;
    private final RequestContextFactory contextFactory;

    @Autowired
    public SearchTechnologiesDatafetcher(
            InternalGrpcClients grpcClients, RequestContextFactory contextFactory) {
        this.grpcClients = grpcClients;
        this.catalogServiceStub = null;
        this.contextFactory = contextFactory;
    }

    SearchTechnologiesDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub) {
        this.grpcClients = null;
        this.catalogServiceStub = catalogServiceStub;
        this.contextFactory = null;
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.SearchTechnologies)
    public TechnologySearchResult searchTechnologies(
            @InputArgument("query") String query, @InputArgument("limit") Integer limit) {
        int effectiveLimit = (limit != null) ? limit : 10;
        RequestContext context =
                contextFactory != null
                        ? contextFactory.create()
                        : RequestContext.newBuilder()
                                .setRequestId(UUID.randomUUID().toString())
                                .build();
        SearchEntitiesRequest request =
                SearchEntitiesRequest.newBuilder()
                        .setQuery(query)
                        .setLimit(effectiveLimit)
                        .setContext(context)
                        .build();

        CatalogServiceGrpc.CatalogServiceBlockingStub stub =
                grpcClients != null ? grpcClients.getCatalogServiceStub() : catalogServiceStub;
        SearchEntitiesResponse response = stub.searchEntities(request);

        List<TechnologyHit> hits =
                response.getResultsList().stream()
                        .map(
                                (SearchHit searchHit) -> {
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
                                    hit.setTechnology(tech);
                                    hit.setLexicalScore((double) searchHit.getLexicalScore());
                                    hit.setSemanticScore((double) searchHit.getSemanticScore());
                                    hit.setMatchedAliases(searchHit.getMatchedAliasesList());
                                    return hit;
                                })
                        .toList();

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
}
