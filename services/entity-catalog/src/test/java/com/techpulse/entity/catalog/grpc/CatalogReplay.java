package com.techpulse.entity.catalog.grpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.entity.catalog.embedding.TextEmbeddingService;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.entity.catalog.repository.SeedCatalogRepository;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import io.grpc.stub.StreamObserver;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Runs the real catalog ranker on fixed offline pools, replacing only retrieval and pgvector I/O.
 */
public final class CatalogReplay {
    record Candidate(
            String id,
            String name,
            List<String> aliases,
            String description,
            List<Double> embedding) {}

    record Pool(String query, List<Double> embedding, List<Candidate> candidates) {}

    /** texts, scores and rerankQuery are null on the substring path. */
    record Result(
            String query,
            List<String> names,
            double elapsedMs,
            List<String> texts,
            List<Float> scores,
            String rerankQuery) {}

    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        Pool[] pools = json.readValue(Path.of(args[0]).toFile(), Pool[].class);
        // "semantic" replays the path that runs when substring lookup finds nothing.
        boolean semantic = args.length > 2 && args[2].equals("semantic");
        for (int i = 0; i < 10; i++) rank(pools[0], semantic);
        List<Result> results = new ArrayList<>();
        for (Pool pool : pools) results.add(rank(pool, semantic));
        json.writeValue(Path.of(args[1]).toFile(), results);
    }

    private static Result rank(Pool pool, boolean semantic) {
        List<Entity> entities =
                pool.candidates().stream()
                        .map(
                                c ->
                                        Entity.newBuilder()
                                                .setId(c.id())
                                                .setCanonicalName(c.name())
                                                .addAllAliases(c.aliases())
                                                .setDescription(c.description())
                                                .setQualityScore(0.85f)
                                                .build())
                        .toList();
        var repo =
                new SeedCatalogRepository() {
                    @Override
                    public CatalogSearchResult searchEntities(String query, int limit, int offset) {
                        if (semantic) return new CatalogSearchResult(List.of(), 0);
                        return new CatalogSearchResult(entities, entities.size());
                    }

                    @Override
                    public Optional<String> resolveAlias(String alias) {
                        return entities.stream()
                                .filter(
                                        e ->
                                                e.getCanonicalName().equalsIgnoreCase(alias)
                                                        || e.getAliasesList().stream()
                                                                .anyMatch(alias::equalsIgnoreCase))
                                .map(Entity::getId)
                                .findFirst();
                    }

                    @Override
                    public Optional<Entity> getEntity(String id) {
                        return entities.stream().filter(e -> e.getId().equals(id)).findFirst();
                    }

                    @Override
                    public List<Entity> batchGetEntities(List<String> ids) {
                        return entities.stream().filter(e -> ids.contains(e.getId())).toList();
                    }

                    @Override
                    public List<EntityEmbedding> batchGetEmbeddings(List<String> ids) {
                        return pool.candidates().stream()
                                .filter(c -> ids.contains(c.id()))
                                .map(
                                        c ->
                                                EntityEmbedding.newBuilder()
                                                        .setId(c.id())
                                                        .addAllEmbedding(
                                                                c.embedding().stream()
                                                                        .map(Double::floatValue)
                                                                        .toList())
                                                        .build())
                                .toList();
                    }

                    @Override
                    public List<EntitySimilarity> nearestEntities(
                            float[] vector, int topK, float minSimilarity) {
                        return pool.candidates().stream()
                                .map(
                                        c -> {
                                            double dot = 0;
                                            for (int i = 0; i < vector.length; i++)
                                                dot += vector[i] * c.embedding().get(i);
                                            return EntitySimilarity.newBuilder()
                                                    .setEntityId(c.id())
                                                    .setSimilarity(
                                                            (float) Math.max(0, Math.min(1, dot)))
                                                    .build();
                                        })
                                .limit(topK)
                                .toList();
                    }

                    @Override
                    public Map<String, Double> similarityFromSeed(String seedId, List<String> ids) {
                        var seed =
                                pool.candidates().stream()
                                        .filter(c -> c.id().equals(seedId))
                                        .findFirst()
                                        .orElseThrow()
                                        .embedding();
                        var similarities = new HashMap<String, Double>();
                        for (Candidate c : pool.candidates()) {
                            double dot = 0;
                            for (int i = 0; i < seed.size(); i++)
                                dot += seed.get(i) * c.embedding().get(i);
                            similarities.put(c.id(), dot);
                        }
                        return similarities;
                    }
                };
        float[] embedding = new float[pool.embedding().size()];
        for (int i = 0; i < embedding.length; i++)
            embedding[i] = pool.embedding().get(i).floatValue();
        var service =
                new CatalogServiceImpl(
                        repo,
                        text ->
                                new TextEmbeddingService.EmbeddingResult(
                                        embedding, "replay", false));
        var request =
                SearchEntitiesRequest.newBuilder()
                        .setQuery(pool.query())
                        .setLimit(50)
                        .setIncludeSemantic(semantic)
                        .build();
        var names = new ArrayList<String>();
        var responses = new ArrayList<SearchEntitiesResponse>();
        long start = System.nanoTime();
        service.searchEntities(
                request,
                new StreamObserver<>() {
                    public void onNext(SearchEntitiesResponse response) {
                        responses.add(response);
                        response.getResultsList()
                                .forEach(hit -> names.add(hit.getEntity().getCanonicalName()));
                    }

                    public void onError(Throwable t) {
                        throw new IllegalStateException(t);
                    }

                    public void onCompleted() {}
                });
        double elapsed = (System.nanoTime() - start) / 1e6;
        if (!semantic) return new Result(pool.query(), names, elapsed, null, null, null);
        var hits = responses.getFirst().getResultsList();
        return new Result(
                pool.query(),
                names,
                elapsed,
                hits.stream()
                        .map(
                                h ->
                                        h.getEntity().getCanonicalName()
                                                + ": "
                                                + h.getEntity().getDescription())
                        .toList(),
                hits.stream().map(SearchHit::getRetrievalScore).toList(),
                responses.getFirst().getRerankQuery());
    }
}
