package com.techpulse.entity.catalog.repository;

import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface CatalogRepository {
    CatalogSearchResult searchEntities(String query, int limit, int offset);

    Optional<String> resolveAlias(String alias);

    Optional<Entity> getEntity(String id);

    List<Entity> batchGetEntities(List<String> ids);

    default List<EntityEmbedding> batchGetEmbeddings(List<String> ids) {
        return List.of();
    }

    default List<AliasEnrichment> listAliasEnrichment() {
        return List.of();
    }

    /**
     * Compute cosine similarity between a seed entity's stored embedding and each candidate's
     * stored embedding. Returns a map keyed by candidate id; candidates without embeddings are
     * omitted. Implementations without pgvector (e.g. the in-memory seed repo) may return empty.
     */
    default Map<String, Double> similarityFromSeed(String seedId, List<String> candidateIds) {
        return Map.of();
    }

    default List<EntitySimilarity> nearestEntities(float[] vector, int topK, float minSimilarity) {
        return List.of();
    }
}
