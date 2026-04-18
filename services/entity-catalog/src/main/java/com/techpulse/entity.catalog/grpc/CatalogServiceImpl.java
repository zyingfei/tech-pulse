package com.techpulse.entity.catalog.grpc;

import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityResponse;
import com.techpulse.proto.catalog.GetEntityRequest;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SemanticNearestNeighborsRequest;
import com.techpulse.proto.catalog.SemanticNearestNeighborsResponse;
import com.techpulse.proto.registry.TaxonomyRef;
import io.grpc.stub.StreamObserver;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class CatalogServiceImpl extends CatalogServiceGrpc.CatalogServiceImplBase {
  private static final String TAXONOMY_VERSION_ID = "taxonomy:v1";
  private static final String EMBEDDING_VERSION = "embedding:v1";
  private static final List<Entity> SEED_ENTITIES =
      List.of(
          entity(
              "java",
              "Java",
              "languages",
              "mature",
              0.8f,
              "High-level, class-based, object-oriented programming language.",
              List.of("java", "jdk", "openjdk")),
          entity(
              "python",
              "Python",
              "languages",
              "growing",
              0.9f,
              "Interpreted high-level programming language for general-purpose programming.",
              List.of("python", "cpython")),
          entity(
              "kubernetes",
              "Kubernetes",
              "infrastructure",
              "mature",
              0.95f,
              "Open-source system for automating deployment, scaling, and management of containerized applications.",
              List.of("k8s", "kubernetes")));
  private static final Map<String, Entity> ENTITIES_BY_ID =
      SEED_ENTITIES.stream().collect(Collectors.toUnmodifiableMap(Entity::getId, entity -> entity));
  private static final Map<String, String> CANONICAL_ID_BY_ALIAS = buildAliasIndex();

  @Override
  public void resolveAlias(
      ResolveAliasRequest request, StreamObserver<ResolveAliasResponse> responseObserver) {
    String canonicalId = CANONICAL_ID_BY_ALIAS.get(normalize(request.getAlias()));
    responseObserver.onNext(
        ResolveAliasResponse.newBuilder()
            .setCanonicalId(canonicalId == null ? "" : canonicalId)
            .setFound(canonicalId != null)
            .build());
    responseObserver.onCompleted();
  }

  @Override
  public void getEntity(
      GetEntityRequest request, StreamObserver<EntityResponse> responseObserver) {
    responseObserver.onNext(
        EntityResponse.newBuilder()
            .setEntity(ENTITIES_BY_ID.getOrDefault(request.getId(), Entity.getDefaultInstance()))
            .build());
    responseObserver.onCompleted();
  }

  @Override
  public void batchGetEntities(
      com.techpulse.proto.catalog.BatchGetEntitiesRequest request,
      StreamObserver<BatchEntityResponse> responseObserver) {
    List<Entity> entities =
        request.getIdsList().stream()
            .map(ENTITIES_BY_ID::get)
            .filter(Objects::nonNull)
            .collect(Collectors.toList());
    responseObserver.onNext(BatchEntityResponse.newBuilder().addAllEntities(entities).build());
    responseObserver.onCompleted();
  }

  @Override
  public void searchEntities(
      SearchEntitiesRequest request, StreamObserver<SearchEntitiesResponse> responseObserver) {
    String normalizedQuery = normalize(request.getQuery());
    int offset = Math.max(0, request.getOffset());
    int limit = request.getLimit() > 0 ? request.getLimit() : SEED_ENTITIES.size();

    List<Entity> matchingEntities =
        SEED_ENTITIES.stream()
            .filter(entity -> matchesQuery(entity, normalizedQuery))
            .collect(Collectors.toList());

    SearchEntitiesResponse response =
        SearchEntitiesResponse.newBuilder()
            .addAllResults(
                matchingEntities.stream().skip(offset).limit(limit).collect(Collectors.toList()))
            .setTotalCount(matchingEntities.size())
            .build();

    responseObserver.onNext(response);
    responseObserver.onCompleted();
  }

  @Override
  public void semanticNearestNeighbors(
      SemanticNearestNeighborsRequest request,
      StreamObserver<SemanticNearestNeighborsResponse> responseObserver) {
    Entity target = ENTITIES_BY_ID.get(request.getId());
    String targetCategory = target == null ? "" : target.getCategory();
    int limit = request.getLimit() > 0 ? request.getLimit() : 3;

    List<Entity> neighbors =
        SEED_ENTITIES.stream()
            .filter(entity -> !entity.getId().equals(request.getId()))
            .sorted(
                Comparator.comparingInt((Entity entity) -> semanticNeighborScore(entity, targetCategory))
                    .thenComparing(Comparator.comparing(Entity::getQualityScore).reversed())
                    .thenComparing(Entity::getId))
            .limit(limit)
            .collect(Collectors.toList());

    responseObserver.onNext(
        SemanticNearestNeighborsResponse.newBuilder().addAllNeighbors(neighbors).build());
    responseObserver.onCompleted();
  }

  private static Entity entity(
      String id,
      String canonicalName,
      String category,
      String maturity,
      float qualityScore,
      String description,
      List<String> aliases) {
    return Entity.newBuilder()
        .setId(id)
        .setName(canonicalName)
        .setCanonicalName(canonicalName)
        .addAllAliases(aliases)
        .setCategory(category)
        .setQualityScore(qualityScore)
        .setEmbeddingVersion(EMBEDDING_VERSION)
        .setDescription(description)
        .setCategoryRef(taxonomyRef(category))
        .setMaturity(maturity)
        .setMaturityRef(taxonomyRef(maturity))
        .build();
  }

  private static boolean matchesQuery(Entity entity, String normalizedQuery) {
    if (normalizedQuery.isEmpty()) {
      return true;
    }

    return contains(entity.getId(), normalizedQuery)
        || contains(entity.getName(), normalizedQuery)
        || contains(entity.getCanonicalName(), normalizedQuery)
        || contains(entity.getCategory(), normalizedQuery)
        || contains(entity.getMaturity(), normalizedQuery)
        || contains(entity.getDescription(), normalizedQuery)
        || entity.getAliasesList().stream().anyMatch(alias -> contains(alias, normalizedQuery));
  }

  private static boolean contains(String value, String normalizedQuery) {
    return value != null && value.toLowerCase(Locale.ROOT).contains(normalizedQuery);
  }

  private static String normalize(String query) {
    return query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
  }

  private static TaxonomyRef taxonomyRef(String key) {
    return TaxonomyRef.newBuilder().setKey(key).setVersionId(TAXONOMY_VERSION_ID).build();
  }

  private static Map<String, String> buildAliasIndex() {
    Map<String, String> aliases = new LinkedHashMap<>();
    for (Entity entity : SEED_ENTITIES) {
      addAlias(aliases, entity.getId(), entity.getId());
      addAlias(aliases, entity.getName(), entity.getId());
      addAlias(aliases, entity.getCanonicalName(), entity.getId());
      for (String alias : entity.getAliasesList()) {
        addAlias(aliases, alias, entity.getId());
      }
    }
    return Map.copyOf(aliases);
  }

  private static void addAlias(Map<String, String> aliases, String alias, String canonicalId) {
    if (alias != null && !alias.isBlank()) {
      aliases.putIfAbsent(normalize(alias), canonicalId);
    }
  }

  private static int semanticNeighborScore(Entity candidate, String targetCategory) {
    if (!targetCategory.isEmpty() && targetCategory.equals(candidate.getCategory())) {
      return 0;
    }
    if ("infrastructure".equals(candidate.getCategory())) {
      return 1;
    }
    if ("backend".equals(candidate.getCategory())) {
      return 2;
    }
    return 3;
  }
}
