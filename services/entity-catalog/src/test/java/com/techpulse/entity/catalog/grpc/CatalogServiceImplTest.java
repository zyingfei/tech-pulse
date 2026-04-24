package com.techpulse.entity.catalog.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.entity.catalog.repository.CatalogRepository;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.Entity;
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
                                List.of(dockerfile, docker), Map.of("dockerfile", 0.449d)));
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
                                Map.of("dockerfile", 0.95d, "dockyard", 0.10d)));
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
                                List.of(dockerfile, docker), Map.of("dockerfile", 0.449d)));
        RecordingObserver<SearchEntitiesResponse> observer = new RecordingObserver<>();

        service.searchEntities(
                SearchEntitiesRequest.newBuilder().setQuery("docker").setLimit(1).build(), observer);

        SearchEntitiesResponse response = observer.value.get();
        assertThat(response.getResultsCount()).isEqualTo(1);
        assertThat(response.getResults(0).getEntity().getId()).isEqualTo("docker");
        assertThat(response.getTotalCount()).isEqualTo(2);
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
                        new StubCatalogRepository(List.of(), Map.of(), List.of(alias)));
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
        private final List<AliasEnrichment> aliasEnrichment;

        private StubCatalogRepository(List<Entity> entities, Map<String, Double> semanticMap) {
            this(entities, semanticMap, List.of());
        }

        private StubCatalogRepository(
                List<Entity> entities,
                Map<String, Double> semanticMap,
                List<AliasEnrichment> aliasEnrichment) {
            this.entities = List.copyOf(entities);
            this.semanticMap = Map.copyOf(semanticMap);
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

        @Override
        public List<AliasEnrichment> listAliasEnrichment() {
            return aliasEnrichment;
        }

        @Override
        public Map<String, Double> similarityFromSeed(String seedId, List<String> candidateIds) {
            return semanticMap;
        }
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
