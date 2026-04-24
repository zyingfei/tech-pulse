package com.techpulse.entity.catalog.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.entity.catalog.embedding.TextEmbeddingService;
import com.techpulse.entity.catalog.repository.CatalogRepository;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.BatchGetEmbeddingsRequest;
import com.techpulse.proto.catalog.BatchGetEmbeddingsResponse;
import com.techpulse.proto.catalog.EmbedTextRequest;
import com.techpulse.proto.catalog.EmbedTextResponse;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import com.techpulse.proto.catalog.FindEntitiesByTextRequest;
import com.techpulse.proto.catalog.FindEntitiesByTextResponse;
import com.techpulse.proto.catalog.GetAliasEnrichmentRequest;
import com.techpulse.proto.catalog.GetAliasEnrichmentResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CatalogServiceImplTest {

    @Test
    void exactMatchRanksAboveHigherQualityPrefixMatch() {
        Entity dockerfile = entity("dockerfile", "Dockerfile", 0.95f);
        Entity docker = entity("docker", "Docker", 0.65f, "docker-engine");
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(
                                List.of(dockerfile, docker), Map.of("dockerfile", 0.449d)),
                        textEmbeddingService(new float[384], false));
        RecordingObserver<SearchEntitiesResponse> observer = new RecordingObserver<>();

        service.searchEntities(
                SearchEntitiesRequest.newBuilder().setQuery("docker").build(), observer);

        SearchEntitiesResponse response = observer.value.get();
        assertThat(response.getResultsCount()).isEqualTo(2);
        assertThat(response.getResults(0).getEntity().getId()).isEqualTo("docker");
        assertThat(response.getResults(1).getEntity().getId()).isEqualTo("dockerfile");
    }

    @Test
    void semanticScoreBreaksLexicalTiesAfterTheSeed() {
        Entity docker = entity("docker", "Docker", 0.60f);
        Entity dockerfile = entity("dockerfile", "Dockerfile", 0.60f);
        Entity dockyard = entity("dockyard", "Dockyard", 0.60f);
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(
                                List.of(docker, dockerfile, dockyard),
                                Map.of("dockerfile", 0.95d, "dockyard", 0.10d)),
                        textEmbeddingService(new float[384], false));
        RecordingObserver<SearchEntitiesResponse> observer = new RecordingObserver<>();

        service.searchEntities(
                SearchEntitiesRequest.newBuilder().setQuery("dock").build(), observer);

        SearchEntitiesResponse response = observer.value.get();
        assertThat(response.getResultsCount()).isEqualTo(3);
        assertThat(response.getResults(0).getEntity().getId()).isEqualTo("docker");
        assertThat(response.getResults(1).getEntity().getId()).isEqualTo("dockerfile");
        assertThat(response.getResults(2).getEntity().getId()).isEqualTo("dockyard");
    }

    @Test
    void limitIsAppliedAfterReranking() {
        Entity dockerfile = entity("dockerfile", "Dockerfile", 0.95f);
        Entity docker = entity("docker", "Docker", 0.65f);
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(
                                List.of(dockerfile, docker), Map.of("dockerfile", 0.449d)),
                        textEmbeddingService(new float[384], false));
        RecordingObserver<SearchEntitiesResponse> observer = new RecordingObserver<>();

        service.searchEntities(
                SearchEntitiesRequest.newBuilder().setQuery("docker").setLimit(1).build(), observer);

        SearchEntitiesResponse response = observer.value.get();
        assertThat(response.getResultsCount()).isEqualTo(1);
        assertThat(response.getResults(0).getEntity().getId()).isEqualTo("docker");
        assertThat(response.getTotalCount()).isEqualTo(2);
    }

    @Test
    void batchGetEmbeddingsReturnsRepositoryEmbeddings() {
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(
                                List.of(entity("docker", "Docker", 0.65f)),
                                Map.of(),
                                List.of(
                                        EntityEmbedding.newBuilder()
                                                .setId("docker")
                                                .addAllEmbedding(List.of(1.0f, 0.0f, 0.0f))
                                                .setModelVersion("all-MiniLM-L6-v2")
                                                .build()),
                                List.of()),
                        textEmbeddingService(new float[384], false));
        RecordingObserver<BatchGetEmbeddingsResponse> observer = new RecordingObserver<>();

        service.batchGetEmbeddings(
                BatchGetEmbeddingsRequest.newBuilder().addIds("docker").build(), observer);

        BatchGetEmbeddingsResponse response = observer.value.get();
        assertThat(response.getEmbeddingsCount()).isEqualTo(1);
        assertThat(response.getEmbeddings(0).getId()).isEqualTo("docker");
        assertThat(response.getEmbeddings(0).getModelVersion()).isEqualTo("all-MiniLM-L6-v2");
    }

    @Test
    void embedTextDelegatesToEmbeddingService() {
        float[] embedding = new float[384];
        embedding[0] = 1.0f;
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(List.of(), Map.of()),
                        textEmbeddingService(embedding, false));
        RecordingObserver<EmbedTextResponse> observer = new RecordingObserver<>();

        service.embedText(EmbedTextRequest.newBuilder().setText("docker").build(), observer);

        EmbedTextResponse response = observer.value.get();
        assertThat(response.getEmbeddingCount()).isEqualTo(384);
        assertThat(response.getEmbedding(0)).isEqualTo(1.0f);
        assertThat(response.getDegraded()).isFalse();
    }

    @Test
    void findEntitiesByTextReturnsRepositoryMatches() {
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(
                                List.of(),
                                Map.of(),
                                List.of(),
                                List.of(
                                        EntitySimilarity.newBuilder()
                                                .setEntityId("qemu")
                                                .setSimilarity(0.81f)
                                                .build())),
                        textEmbeddingService(unitVector(), false));
        RecordingObserver<FindEntitiesByTextResponse> observer = new RecordingObserver<>();

        service.findEntitiesByText(
                FindEntitiesByTextRequest.newBuilder()
                        .setText("lightweight hypervisor")
                        .build(),
                observer);

        FindEntitiesByTextResponse response = observer.value.get();
        assertThat(response.getDegraded()).isFalse();
        assertThat(response.getMatchesCount()).isEqualTo(1);
        assertThat(response.getMatches(0).getEntityId()).isEqualTo("qemu");
    }

    @Test
    void findEntitiesByTextMarksResponseDegradedWhenEmbeddingUnavailable() {
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(List.of(), Map.of()),
                        textEmbeddingService(new float[0], true));
        RecordingObserver<FindEntitiesByTextResponse> observer = new RecordingObserver<>();

        service.findEntitiesByText(
                FindEntitiesByTextRequest.newBuilder().setText("docker").build(), observer);

        assertThat(observer.value.get().getDegraded()).isTrue();
        assertThat(observer.value.get().getMatchesCount()).isZero();
    }

    @Test
    void getAliasEnrichmentReturnsRepositoryRows() {
        AliasEnrichment alias =
                AliasEnrichment.newBuilder()
                        .setEntityId("aws")
                        .setAliasText("cloud")
                        .setMatchPolicy("title_heading_only")
                        .setAliasKind("common_word")
                        .setSurfaceable(true)
                        .setAmbiguityScore(0.9f)
                        .build();
        CatalogServiceImpl service =
                new CatalogServiceImpl(
                        new StubCatalogRepository(
                                List.of(), Map.of(), List.of(), List.of(), List.of(alias)),
                        textEmbeddingService(new float[384], false));
        RecordingObserver<GetAliasEnrichmentResponse> observer = new RecordingObserver<>();

        service.getAliasEnrichment(GetAliasEnrichmentRequest.getDefaultInstance(), observer);

        assertThat(observer.value.get().getAliasesList()).containsExactly(alias);
    }

    private static Entity entity(String id, String canonicalName, float qualityScore, String... aliases) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(canonicalName)
                .setQualityScore(qualityScore)
                .addAllAliases(List.of(aliases))
                .build();
    }

    private static final class StubCatalogRepository implements CatalogRepository {
        private final List<Entity> entities;
        private final Map<String, Double> semanticMap;
        private final List<EntityEmbedding> embeddings;
        private final List<EntitySimilarity> nearestEntities;
        private final List<AliasEnrichment> aliasEnrichment;

        private StubCatalogRepository(List<Entity> entities, Map<String, Double> semanticMap) {
            this(entities, semanticMap, List.of(), List.of(), List.of());
        }

        private StubCatalogRepository(
                List<Entity> entities,
                Map<String, Double> semanticMap,
                List<EntityEmbedding> embeddings,
                List<EntitySimilarity> nearestEntities) {
            this(entities, semanticMap, embeddings, nearestEntities, List.of());
        }

        private StubCatalogRepository(
                List<Entity> entities,
                Map<String, Double> semanticMap,
                List<EntityEmbedding> embeddings,
                List<EntitySimilarity> nearestEntities,
                List<AliasEnrichment> aliasEnrichment) {
            this.entities = List.copyOf(entities);
            this.semanticMap = Map.copyOf(semanticMap);
            this.embeddings = List.copyOf(embeddings);
            this.nearestEntities = List.copyOf(nearestEntities);
            this.aliasEnrichment = List.copyOf(aliasEnrichment);
        }

        @Override
        public CatalogSearchResult searchEntities(String query, int limit, int offset) {
            return new CatalogSearchResult(entities, entities.size());
        }

        @Override
        public Optional<String> resolveAlias(String alias) {
            return Optional.empty();
        }

        @Override
        public Optional<Entity> getEntity(String id) {
            return entities.stream().filter(entity -> entity.getId().equals(id)).findFirst();
        }

        @Override
        public List<Entity> batchGetEntities(List<String> ids) {
            return entities.stream().filter(entity -> ids.contains(entity.getId())).toList();
        }

        public List<EntityEmbedding> batchGetEmbeddings(List<String> ids) {
            return embeddings.stream().filter(embedding -> ids.contains(embedding.getId())).toList();
        }

        @Override
        public List<AliasEnrichment> listAliasEnrichment() {
            return aliasEnrichment;
        }

        @Override
        public Map<String, Double> similarityFromSeed(String seedId, List<String> candidateIds) {
            return semanticMap;
        }

        @Override
        public List<EntitySimilarity> nearestEntities(float[] vector, int topK, float minSimilarity) {
            return nearestEntities;
        }
    }

    private static TextEmbeddingService textEmbeddingService(float[] embedding, boolean degraded) {
        return text -> new TextEmbeddingService.EmbeddingResult(embedding, "all-MiniLM-L6-v2", degraded);
    }

    private static float[] unitVector() {
        float[] embedding = new float[384];
        embedding[0] = 1.0f;
        return embedding;
    }

    private static final class RecordingObserver<T> implements StreamObserver<T> {
        private final AtomicReference<T> value = new AtomicReference<>();

        @Override
        public void onNext(T value) {
            this.value.set(value);
        }

        @Override
        public void onError(Throwable t) {
            throw new AssertionError(t);
        }

        @Override
        public void onCompleted() {}
    }
}
