package com.techpulse.entity.catalog.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.entity.catalog.embedding.TextEmbeddingService.EmbeddingResult;
import com.techpulse.entity.catalog.grpc.SemanticSearchRanker.Alternative;
import com.techpulse.entity.catalog.repository.CatalogRepository;
import com.techpulse.entity.catalog.repository.CatalogSearchResult;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import io.grpc.stub.StreamObserver;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SemanticSearchRankerTest {
    /** Substring lookup finds nothing, as it does in production for a whole sentence. */
    private static final class Catalog implements CatalogRepository {
        final Map<String, Entity> entities = new LinkedHashMap<>();
        final Map<String, float[]> vectors = new LinkedHashMap<>();

        Catalog add(String name, String description, float quality, float... vector) {
            String id = name.toLowerCase();
            entities.put(
                    id,
                    Entity.newBuilder()
                            .setId(id)
                            .setCanonicalName(name)
                            .setDescription(description)
                            .setQualityScore(quality)
                            .build());
            vectors.put(id, vector);
            return this;
        }

        @Override
        public CatalogSearchResult searchEntities(String query, int limit, int offset) {
            return new CatalogSearchResult(List.of(), 0);
        }

        @Override
        public Optional<String> resolveAlias(String alias) {
            return entities.containsKey(alias) ? Optional.of(alias) : Optional.empty();
        }

        @Override
        public Optional<Entity> getEntity(String id) {
            return Optional.ofNullable(entities.get(id));
        }

        @Override
        public List<Entity> batchGetEntities(List<String> ids) {
            return ids.stream().map(entities::get).toList();
        }

        @Override
        public List<EntityEmbedding> batchGetEmbeddings(List<String> ids) {
            return ids.stream()
                    .map(
                            id -> {
                                var out = EntityEmbedding.newBuilder().setId(id);
                                for (float x : vectors.get(id)) out.addEmbedding(x);
                                return out.build();
                            })
                    .toList();
        }

        @Override
        public List<EntitySimilarity> nearestEntities(float[] vector, int topK, float min) {
            return vectors.entrySet().stream()
                    .map(
                            e ->
                                    EntitySimilarity.newBuilder()
                                            .setEntityId(e.getKey())
                                            .setSimilarity(
                                                    vector[0] * e.getValue()[0]
                                                            + vector[1] * e.getValue()[1])
                                            .build())
                    .sorted(Comparator.comparingDouble(EntitySimilarity::getSimilarity).reversed())
                    .limit(topK)
                    .toList();
        }
    }

    private static SearchEntitiesResponse search(
            Catalog catalog, String query, int limit, int offset, float... embedding) {
        return search(catalog, true, query, limit, offset, embedding);
    }

    private static SearchEntitiesResponse search(
            Catalog catalog,
            boolean semantic,
            String query,
            int limit,
            int offset,
            float... embedding) {
        var service =
                new CatalogServiceImpl(
                        catalog,
                        t -> new EmbeddingResult(embedding, "test", embedding.length == 0));
        var out = new AtomicReference<SearchEntitiesResponse>();
        service.searchEntities(
                SearchEntitiesRequest.newBuilder()
                        .setQuery(query)
                        .setLimit(limit)
                        .setOffset(offset)
                        .setIncludeSemantic(semantic)
                        .build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(SearchEntitiesResponse response) {
                        out.set(response);
                    }

                    @Override
                    public void onError(Throwable t) {
                        throw new AssertionError(t);
                    }

                    @Override
                    public void onCompleted() {}
                });
        return out.get();
    }

    private static List<String> names(SearchEntitiesResponse response) {
        return response.getResultsList().stream()
                .map(h -> h.getEntity().getCanonicalName())
                .toList();
    }

    private static List<String> readings(String query) {
        return Alternative.parse(query).stream().map(r -> r.name() + "|" + r.rest()).toList();
    }

    @Test
    void findsTheProductToReplaceOnEitherSideOfThePhrase() {
        // Longer names first, then the ones next to the phrase.
        assertThat(readings("Foo Bar alternative for batch jobs"))
                .containsExactly(
                        "foo bar|for batch jobs", "bar|for batch jobs", "foo|for batch jobs");
        assertThat(readings("a job runner like Foo Bar"))
                .containsExactly(
                        "foo bar|a job runner", "foo|a job runner bar", "bar|a job runner foo");
        assertThat(readings("alternatives to C++")).containsExactly("c++|");
        assertThat(readings("likely job runners")).isEmpty();
    }

    @Test
    void readsOtherWaysToAskForAReplacement() {
        assertThat(readings("open source alternative to Foo")).containsExactly("foo|open source");
        assertThat(readings("lighter alternative to Foo")).containsExactly("foo|lighter");
        assertThat(readings("Foo open source alternative")).containsExactly("foo|");
        assertThat(readings("self hosted equivalent of Foo")).containsExactly("foo|self hosted");
        assertThat(readings("Foo or something lighter")).containsExactly("foo|lighter");
        assertThat(readings("Foo vs")).containsExactly("foo|");
        assertThat(readings("switching from Foo")).containsExactly("foo|");
        // Common words can be package names, but not here.
        assertThat(readings("an alternative to our old app")).doesNotContain("old|", "app|");
    }

    @Test
    void alternativeRanksNeighboursOfTheProductAndLeavesItOut() {
        // Unrelated is closest to the query's words. Similar is closest to Foo, which decides.
        var catalog =
                new Catalog()
                        .add("Foo", "Runs nightly jobs.", 0.9f, 0.6f, 0.8f)
                        .add("Unrelated", "Word games", 0.1f, 0.8f, -0.6f)
                        .add("Similar", "Also runs jobs", 0.1f, 0.5f, 0.866f);

        var response = search(catalog, "Foo alternative for batch", 10, 0, 1f, 0f);

        assertThat(names(response)).containsExactly("Similar", "Unrelated");
        assertThat(response.getResults(0).getRetrievalScore())
                .isCloseTo(
                        0.5f + 0.3f * 0.1f + 0.5f * (0.6f * 0.5f + 0.8f * 0.866f),
                        org.assertj.core.data.Offset.offset(1e-4f));
        assertThat(response.getRerankQuery())
                .isEqualTo("alternative to Foo (Runs nightly jobs.) for batch");
        assertThat(response.getResults(0).getLexicalScore()).isLessThan(0.9f);
    }

    @Test
    void namedEntityComesFirstUnlessItIsObscure() {
        var catalog =
                new Catalog()
                        .add("Foo", "Job runner", 0.9f, 0.1f, 0.995f)
                        .add("made", "Obscure package", 0.1f, 0.0f, 1f)
                        .add("Other", "Something else", 0.9f, 1f, 0f);

        var response = search(catalog, "who made Foo", 10, 0, 1f, 0f);

        assertThat(names(response)).containsExactly("Foo", "Other", "made");
        assertThat(response.getRerankQuery()).isEqualTo("who made Foo");
    }

    @Test
    void ordinaryWordIsNotAMention() {
        var catalog =
                new Catalog()
                        .add("Processing", "Graphics language", 0.9f, 0.1f, 0.995f)
                        .add("Worker", "Runs queued jobs", 0.9f, 1f, 0f);

        assertThat(names(search(catalog, "background job processing", 5, 0, 1f, 0f)))
                .containsExactly("Worker", "Processing");
        assertThat(names(search(catalog, "sketches in Processing", 5, 0, 1f, 0f)))
                .containsExactly("Processing", "Worker");
        assertThat(names(search(catalog, "who made processing", 5, 0, 1f, 0f)))
                .containsExactly("Processing", "Worker");
    }

    @Test
    void addOnsOfAMissingProductAreNotAlternatives() {
        var catalog =
                new Catalog()
                        .add("foocms-client", "Library", 0.1f, 1f, 0f)
                        .add("Other", "Content management", 0.1f, 0.5f, 0f);

        assertThat(names(search(catalog, "FooCMS alternatives", 5, 0, 1f, 0f)))
                .containsExactly("Other");
        // Not asking for a replacement: the client is a fair answer.
        assertThat(names(search(catalog, "FooCMS client", 5, 0, 1f, 0f)))
                .containsExactly("foocms-client", "Other");
    }

    @Test
    void pagesAndFailsSoftly() {
        var catalog =
                new Catalog()
                        .add("A", "", 0f, 1f, 0f)
                        .add("B", "", 0f, 0.5f, 0f)
                        .add("C", "", 0f, 0f, 0f);
        var page = search(catalog, "two words", 1, 1, 1f, 0f);
        assertThat(names(page)).containsExactly("B");
        assertThat(page.getTotalCount()).isEqualTo(3);
        assertThat(names(search(catalog, "two words", 5, 9, 1f, 0f))).isEmpty();
        assertThat(names(search(catalog, "two words", 5, 0))).isEmpty();
        // Callers that did not ask for it, such as page annotation, still get no match.
        assertThat(names(search(catalog, false, "two words", 5, 0, 1f, 0f))).isEmpty();
        // One unknown word is a failed lookup, not a description.
        assertThat(names(search(catalog, "oneword", 5, 0, 1f, 0f))).isEmpty();
        // The product is unknown: fall back to plain semantic search on the whole query.
        assertThat(search(catalog, "Nope alternative", 5, 0, 1f, 0f).getRerankQuery())
                .isEqualTo("Nope alternative");
    }
}
