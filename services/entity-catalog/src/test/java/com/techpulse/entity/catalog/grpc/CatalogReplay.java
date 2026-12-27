package com.techpulse.entity.catalog.grpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.entity.catalog.repository.SeedCatalogRepository;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;

import io.grpc.stub.StreamObserver;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the real catalog ranker on fixed offline pools, replacing only retrieval and pgvector I/O.
 */
public final class CatalogReplay {
    record Candidate(String id, String name, List<String> aliases, List<Double> embedding) {}

    record Pool(String query, List<Candidate> candidates) {}

    record Result(String query, List<String> names, double elapsedMs) {}

    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        Pool[] pools = json.readValue(Path.of(args[0]).toFile(), Pool[].class);
        for (int i = 0; i < 10; i++) rank(pools[0]);
        List<Result> results = new ArrayList<>();
        for (Pool pool : pools) results.add(rank(pool));
        json.writeValue(Path.of(args[1]).toFile(), results);
    }

    private static Result rank(Pool pool) {
        List<Entity> entities =
                pool.candidates().stream()
                        .map(
                                c ->
                                        Entity.newBuilder()
                                                .setId(c.id())
                                                .setCanonicalName(c.name())
                                                .addAllAliases(c.aliases())
                                                .setQualityScore(0.85f)
                                                .build())
                        .toList();
        var repo =
                new SeedCatalogRepository() {
                    @Override
                    public CatalogSearchResult searchEntities(String query, int limit, int offset) {
                        return new CatalogSearchResult(entities, entities.size());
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
        var service = new CatalogServiceImpl(repo, null);
        var request =
                SearchEntitiesRequest.newBuilder().setQuery(pool.query()).setLimit(50).build();
        var names = new ArrayList<String>();
        long start = System.nanoTime();
        service.searchEntities(
                request,
                new StreamObserver<>() {
                    public void onNext(SearchEntitiesResponse response) {
                        response.getResultsList()
                                .forEach(hit -> names.add(hit.getEntity().getCanonicalName()));
                    }

                    public void onError(Throwable t) {
                        throw new IllegalStateException(t);
                    }

                    public void onCompleted() {}
                });
        return new Result(pool.query(), names, (System.nanoTime() - start) / 1e6);
    }
}
