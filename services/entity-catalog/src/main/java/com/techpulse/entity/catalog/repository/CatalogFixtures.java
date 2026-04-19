package com.techpulse.entity.catalog.repository;

import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.registry.TaxonomyRef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

final class CatalogFixtures {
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
              List.of("jdk", "openjdk")),
          entity(
              "python",
              "Python",
              "languages",
              "growing",
              0.9f,
              "Interpreted high-level programming language for general-purpose programming.",
              List.of("cpython")),
          entity(
              "kubernetes",
              "Kubernetes",
              "infrastructure",
              "mature",
              0.95f,
              "Open-source system for automating deployment, scaling, and management of containerized applications.",
              List.of("k8s")));
  private static final Map<String, Entity> ENTITIES_BY_ID =
      SEED_ENTITIES.stream()
          .collect(Collectors.toUnmodifiableMap(Entity::getId, entity -> entity));
  private static final Map<String, String> CANONICAL_ID_BY_ALIAS = buildAliasIndex();

  private CatalogFixtures() {}

  static List<Entity> seedEntities() {
    return SEED_ENTITIES;
  }

  static Optional<String> resolveAlias(String alias) {
    String normalizedAlias = normalize(alias);
    if (normalizedAlias.isEmpty()) {
      return Optional.empty();
    }
    return Optional.ofNullable(CANONICAL_ID_BY_ALIAS.get(normalizedAlias));
  }

  static Optional<Entity> getEntity(String id) {
    String normalizedId = normalize(id);
    if (normalizedId.isEmpty()) {
      return Optional.empty();
    }
    return Optional.ofNullable(ENTITIES_BY_ID.get(normalizedId));
  }

  static CatalogSearchResult search(String query, int limit, int offset) {
    String normalizedQuery = normalize(query);
    int effectiveLimit = limit > 0 ? limit : Integer.MAX_VALUE;
    int effectiveOffset = Math.max(0, offset);

    List<Entity> matchingEntities =
        SEED_ENTITIES.stream()
            .filter(entity -> matchesQuery(entity, normalizedQuery))
            .toList();

    if (effectiveOffset >= matchingEntities.size()) {
      return new CatalogSearchResult(List.of(), matchingEntities.size());
    }

    int endIndex = Math.min(matchingEntities.size(), effectiveOffset + effectiveLimit);
    return new CatalogSearchResult(
        matchingEntities.subList(effectiveOffset, endIndex), matchingEntities.size());
  }

  static List<Entity> batchGetEntities(List<String> ids) {
    return ids.stream().map(CatalogFixtures::getEntity).flatMap(Optional::stream).toList();
  }

  static Entity mergeSeedDefaults(Entity entity) {
    Entity seed = ENTITIES_BY_ID.get(normalize(entity.getId()));
    if (seed == null) {
      return mergeWithoutSeedDefaults(entity);
    }

    Entity.Builder builder = seed.toBuilder();
    overlay(builder, entity);
    return builder.build();
  }

  private static Entity mergeWithoutSeedDefaults(Entity entity) {
    Entity.Builder builder = entity.toBuilder();

    if (builder.getName().isBlank()) {
      builder.setName(builder.getId());
    }
    if (builder.getCanonicalName().isBlank()) {
      builder.setCanonicalName(builder.getName());
    }
    if (builder.getCategory().isBlank()) {
      builder.setCategory("");
    }
    if (builder.getMaturity().isBlank()) {
      builder.setMaturity(deriveMaturity(builder.getQualityScore()));
    }
    if (builder.getAliasesList().isEmpty() && !builder.getName().isBlank()) {
      builder.addAliases(builder.getName());
    }
    builder.setCategoryRef(taxonomyRef(builder.getCategory()));
    builder.setMaturityRef(taxonomyRef(builder.getMaturity()));
    return builder.build();
  }

  private static void overlay(Entity.Builder builder, Entity entity) {
    if (!entity.getName().isBlank()) {
      builder.setName(entity.getName());
    }
    if (!entity.getCanonicalName().isBlank()) {
      builder.setCanonicalName(entity.getCanonicalName());
    }
    if (!entity.getDescription().isBlank()) {
      builder.setDescription(entity.getDescription());
    }
    if (!entity.getCategory().isBlank()) {
      builder.setCategory(entity.getCategory());
    }
    if (Float.compare(entity.getQualityScore(), 0.0f) != 0) {
      builder.setQualityScore(entity.getQualityScore());
    }
    if (!entity.getEmbeddingVersion().isBlank()) {
      builder.setEmbeddingVersion(entity.getEmbeddingVersion());
    }
    if (!entity.getMaturity().isBlank()) {
      builder.setMaturity(entity.getMaturity());
    }
    if (!entity.getAliasesList().isEmpty()) {
      LinkedHashSet<String> aliases = new LinkedHashSet<>(builder.getAliasesList());
      aliases.addAll(entity.getAliasesList());
      builder.clearAliases();
      builder.addAllAliases(aliases);
    }

    builder.setCategoryRef(taxonomyRef(builder.getCategory()));
    builder.setMaturityRef(taxonomyRef(builder.getMaturity()));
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

  private static String normalize(String value) {
    return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
  }

  private static String deriveMaturity(float qualityScore) {
    if (qualityScore >= 0.9f) {
      return "mature";
    }
    if (qualityScore >= 0.75f) {
      return "growing";
    }
    return "new";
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

  private static TaxonomyRef taxonomyRef(String key) {
    return TaxonomyRef.newBuilder().setKey(key).setVersionId(TAXONOMY_VERSION_ID).build();
  }
}
