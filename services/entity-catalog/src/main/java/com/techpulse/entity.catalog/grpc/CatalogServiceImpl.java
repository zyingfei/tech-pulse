package com.techpulse.entity.catalog.grpc;

import com.techpulse.entity.catalog.repository.CatalogRepository;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityResponse;
import com.techpulse.proto.catalog.GetEntityRequest;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.catalog.SemanticNearestNeighborsRequest;
import com.techpulse.proto.catalog.SemanticNearestNeighborsResponse;
import com.techpulse.proto.catalog.SemanticNeighbor;
import io.grpc.stub.StreamObserver;
import java.util.Comparator;
import java.util.List;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class CatalogServiceImpl extends CatalogServiceGrpc.CatalogServiceImplBase {
    private final CatalogRepository catalogRepository;

    public CatalogServiceImpl(CatalogRepository catalogRepository) {
        this.catalogRepository = catalogRepository;
    }

    @Override
    public void resolveAlias(
            ResolveAliasRequest request, StreamObserver<ResolveAliasResponse> responseObserver) {
        String alias = request.getAlias();
        String canonicalId = catalogRepository.resolveAlias(alias).orElse("");
        responseObserver.onNext(
                ResolveAliasResponse.newBuilder()
                        .setCanonicalId(canonicalId)
                        .setFound(!canonicalId.isEmpty())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void getEntity(
            GetEntityRequest request, StreamObserver<EntityResponse> responseObserver) {
        Entity entity =
                catalogRepository.getEntity(request.getId()).orElse(Entity.getDefaultInstance());
        responseObserver.onNext(EntityResponse.newBuilder().setEntity(entity).build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchGetEntities(
            com.techpulse.proto.catalog.BatchGetEntitiesRequest request,
            StreamObserver<BatchEntityResponse> responseObserver) {
        responseObserver.onNext(
                BatchEntityResponse.newBuilder()
                        .addAllEntities(catalogRepository.batchGetEntities(request.getIdsList()))
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void searchEntities(
            SearchEntitiesRequest request,
            StreamObserver<SearchEntitiesResponse> responseObserver) {
        int offset = Math.max(0, request.getOffset());
        int limit = request.getLimit() > 0 ? request.getLimit() : Integer.MAX_VALUE;
        CatalogSearchResult result =
                catalogRepository.searchEntities(request.getQuery(), limit, offset);

        List<SearchHit> hits =
                result.entities().stream()
                        .map(e -> SearchHit.newBuilder().setEntity(e).build())
                        .toList();

        responseObserver.onNext(
                SearchEntitiesResponse.newBuilder()
                        .addAllResults(hits)
                        .setTotalCount(result.totalCount())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void semanticNearestNeighbors(
            SemanticNearestNeighborsRequest request,
            StreamObserver<SemanticNearestNeighborsResponse> responseObserver) {
        Entity target =
                catalogRepository.getEntity(request.getId()).orElse(Entity.getDefaultInstance());
        String targetCategory = target.getCategoryRef().getKey();
        int limit = request.getLimit() > 0 ? request.getLimit() : 3;

        List<Entity> allEntities =
                catalogRepository.searchEntities("", Integer.MAX_VALUE, 0).entities();
        List<Entity> neighbors =
                allEntities.stream()
                        .filter(entity -> !entity.getId().equals(request.getId()))
                        .sorted(
                                Comparator.comparingInt(
                                                (Entity entity) ->
                                                        semanticNeighborScore(
                                                                entity, targetCategory))
                                        .thenComparing(
                                                Comparator.comparing(Entity::getQualityScore)
                                                        .reversed())
                                        .thenComparing(Entity::getId))
                        .limit(limit)
                        .toList();

        List<SemanticNeighbor> semanticNeighbors =
                neighbors.stream()
                        .map(e -> SemanticNeighbor.newBuilder().setEntity(e).build())
                        .toList();

        responseObserver.onNext(
                SemanticNearestNeighborsResponse.newBuilder()
                        .addAllNeighbors(semanticNeighbors)
                        .build());
        responseObserver.onCompleted();
    }

    private static int semanticNeighborScore(Entity candidate, String targetCategory) {
        String candidateCategory = candidate.getCategoryRef().getKey();
        if (!targetCategory.isEmpty() && targetCategory.equals(candidateCategory)) {
            return 0;
        }
        if ("infrastructure".equals(candidateCategory)) {
            return 1;
        }
        if ("backend".equals(candidateCategory)) {
            return 2;
        }
        return 3;
    }
}
