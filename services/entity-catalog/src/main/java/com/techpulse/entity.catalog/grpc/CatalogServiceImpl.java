package com.techpulse.entity.catalog.grpc;

import com.techpulse.entity.catalog.embedding.TextEmbeddingService;
import com.techpulse.entity.catalog.repository.CatalogRepository;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.proto.catalog.BatchGetEmbeddingsRequest;
import com.techpulse.proto.catalog.BatchGetEmbeddingsResponse;
import com.techpulse.proto.catalog.GetAliasEnrichmentRequest;
import com.techpulse.proto.catalog.GetAliasEnrichmentResponse;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.EmbedTextRequest;
import com.techpulse.proto.catalog.EmbedTextResponse;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityResponse;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.FindEntitiesByTextRequest;
import com.techpulse.proto.catalog.FindEntitiesByTextResponse;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class CatalogServiceImpl extends CatalogServiceGrpc.CatalogServiceImplBase {
    private final CatalogRepository catalogRepository;
    private final TextEmbeddingService textEmbeddingService;
    private final SemanticSearchRanker semanticSearch;

    public CatalogServiceImpl(
            CatalogRepository catalogRepository, TextEmbeddingService textEmbeddingService) {
        this.catalogRepository = catalogRepository;
        this.textEmbeddingService = textEmbeddingService;
        this.semanticSearch = new SemanticSearchRanker(catalogRepository, textEmbeddingService);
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
    public void batchGetEmbeddings(
            BatchGetEmbeddingsRequest request,
            StreamObserver<BatchGetEmbeddingsResponse> responseObserver) {
        List<EntityEmbedding> embeddings = catalogRepository.batchGetEmbeddings(request.getIdsList());
        responseObserver.onNext(
                BatchGetEmbeddingsResponse.newBuilder().addAllEmbeddings(embeddings).build());
        responseObserver.onCompleted();
    }

    @Override
    public void searchEntities(
            SearchEntitiesRequest request,
            StreamObserver<SearchEntitiesResponse> responseObserver) {
        int offset = Math.max(0, request.getOffset());
        int limit = request.getLimit() > 0 ? request.getLimit() : Integer.MAX_VALUE;
        CatalogSearchResult result =
                catalogRepository.searchEntities(request.getQuery(), Integer.MAX_VALUE, 0);

        String normalizedQuery = request.getQuery().trim().toLowerCase(Locale.ROOT);

        // No name contains a whole sentence, so a descriptive query is answered by meaning. Opt-in:
        // page annotation looks up titles here and relies on "no match" meaning none.
        if (request.getIncludeSemantic()
                && result.entities().isEmpty()
                && normalizedQuery.contains(" ")) {
            SemanticSearchRanker.Ranked ranked = semanticSearch.search(request.getQuery().trim());
            List<SearchHit> hits = ranked.hits();
            int from = Math.min(offset, hits.size());
            int to = (int) Math.min(hits.size(), (long) from + limit);
            responseObserver.onNext(
                    SearchEntitiesResponse.newBuilder()
                            .addAllResults(hits.subList(from, to))
                            .setTotalCount(hits.size())
                            .setRerankQuery(ranked.rerankQuery())
                            .build());
            responseObserver.onCompleted();
            return;
        }

        List<Entity> entities = result.entities();
        List<Float> lexicalScores = new ArrayList<>(entities.size());
        for (Entity e : entities) {
            lexicalScores.add(computeLexicalScore(e, normalizedQuery));
        }

        int seedIdx = -1;
        float topLex = -1.0f;
        for (int i = 0; i < entities.size(); i++) {
            if (lexicalScores.get(i) > topLex) {
                topLex = lexicalScores.get(i);
                seedIdx = i;
            }
        }
        Map<String, Double> semanticMap = Map.of();
        if (seedIdx >= 0 && !normalizedQuery.isEmpty() && entities.size() > 1) {
            List<String> candidateIds = new ArrayList<>(entities.size() - 1);
            for (int i = 0; i < entities.size(); i++) {
                if (i != seedIdx) {
                    candidateIds.add(entities.get(i).getId());
                }
            }
            semanticMap =
                    catalogRepository.similarityFromSeed(
                            entities.get(seedIdx).getId(), candidateIds);
        }

        List<SearchHit> hits = new ArrayList<>(entities.size());
        for (int i = 0; i < entities.size(); i++) {
            Entity e = entities.get(i);
            float semantic;
            if (i == seedIdx) {
                semantic = normalizedQuery.isEmpty() ? 0.0f : 1.0f;
            } else {
                Double sim = semanticMap.get(e.getId());
                semantic = sim != null ? sim.floatValue() : 0.0f;
            }
            SearchHit hit =
                    SearchHit.newBuilder()
                            .setEntity(e)
                            .setLexicalScore(lexicalScores.get(i))
                            .setSemanticScore(semantic)
                            .build();
            hits.add(
                    hit.toBuilder()
                            .setRetrievalScore((float) compositeSearchScore(hit))
                            .build());
        }

        hits.sort(searchRankingComparator());

        List<SearchHit> rankedHits;
        if (offset >= hits.size()) {
            rankedHits = List.of();
        } else {
            int endIndex = (int) Math.min(hits.size(), (long) offset + limit);
            rankedHits = hits.subList(offset, endIndex);
        }

        responseObserver.onNext(
                SearchEntitiesResponse.newBuilder()
                        .addAllResults(rankedHits)
                        .setTotalCount(result.totalCount())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void getAliasEnrichment(
            GetAliasEnrichmentRequest request,
            StreamObserver<GetAliasEnrichmentResponse> responseObserver) {
        responseObserver.onNext(
                GetAliasEnrichmentResponse.newBuilder()
                        .addAllAliases(catalogRepository.listAliasEnrichment())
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

    @Override
    public void embedText(
            EmbedTextRequest request, StreamObserver<EmbedTextResponse> responseObserver) {
        TextEmbeddingService.EmbeddingResult result = textEmbeddingService.embed(request.getText());
        responseObserver.onNext(
                EmbedTextResponse.newBuilder()
                        .addAllEmbedding(toFloatList(result.embedding()))
                        .setModelVersion(result.modelVersion())
                        .setDegraded(result.degraded())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void findEntitiesByText(
            FindEntitiesByTextRequest request,
            StreamObserver<FindEntitiesByTextResponse> responseObserver) {
        TextEmbeddingService.EmbeddingResult pageVector = textEmbeddingService.embed(request.getText());
        if (pageVector.degraded() || pageVector.embedding().length == 0) {
            responseObserver.onNext(
                    FindEntitiesByTextResponse.newBuilder()
                            .setDegraded(true)
                            .setModelVersion(pageVector.modelVersion())
                            .build());
            responseObserver.onCompleted();
            return;
        }

        try {
            int topK = request.getTopK() > 0 ? request.getTopK() : 25;
            float minSimilarity = request.getMinSimilarity() > 0f ? request.getMinSimilarity() : 0.35f;
            responseObserver.onNext(
                    FindEntitiesByTextResponse.newBuilder()
                            .addAllMatches(
                                    catalogRepository.nearestEntities(
                                            pageVector.embedding(), topK, minSimilarity))
                            .setModelVersion(pageVector.modelVersion())
                            .build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            responseObserver.onNext(
                    FindEntitiesByTextResponse.newBuilder()
                            .setDegraded(true)
                            .setModelVersion(pageVector.modelVersion())
                            .build());
            responseObserver.onCompleted();
        }
    }

    /** Score: 1.0 exact name/id, 0.9 exact alias, 0.75 prefix, 0.5 substring, 0.0 empty query. */
    private static float computeLexicalScore(Entity entity, String query) {
        if (query.isEmpty()) return 0.0f;
        String name = entity.getCanonicalName().toLowerCase();
        String id = entity.getId().toLowerCase();
        if (name.equals(query) || id.equals(query)) return 1.0f;
        for (String alias : entity.getAliasesList()) {
            if (alias.toLowerCase().equals(query)) return 0.9f;
        }
        if (name.startsWith(query) || id.startsWith(query)) return 0.75f;
        for (String alias : entity.getAliasesList()) {
            if (alias.toLowerCase().startsWith(query)) return 0.7f;
        }
        if (name.contains(query) || id.contains(query)) return 0.5f;
        for (String alias : entity.getAliasesList()) {
            if (alias.toLowerCase().contains(query)) return 0.4f;
        }
        return 0.3f;
    }

    private static Comparator<SearchHit> searchRankingComparator() {
        return Comparator.comparingDouble(CatalogServiceImpl::compositeSearchScore)
                .reversed()
                .thenComparing(
                        Comparator.comparingDouble((SearchHit hit) -> hit.getLexicalScore())
                                .reversed())
                .thenComparing(
                        Comparator.comparingDouble((SearchHit hit) -> hit.getSemanticScore())
                                .reversed())
                .thenComparing(
                        Comparator.comparingDouble(
                                        (SearchHit hit) -> hit.getEntity().getQualityScore())
                                .reversed())
                .thenComparing(hit -> hit.getEntity().getId());
    }

    private static double compositeSearchScore(SearchHit hit) {
        return (0.6d * hit.getLexicalScore())
                + (0.3d * hit.getSemanticScore())
                + (0.1d * hit.getEntity().getQualityScore());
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

    private static List<Float> toFloatList(float[] values) {
        List<Float> floats = new ArrayList<>(values.length);
        for (float value : values) {
            floats.add(value);
        }
        return floats;
    }
}
