package com.techpulse.gateway.ranking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.datafetchers.DiscoverTechnologiesDatafetcher;
import com.techpulse.gateway.datafetchers.SearchTechnologiesDatafetcher;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.ranking.CrossEncoderReranker.Hit;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ServerCalls;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class CrossEncoderRerankerTest {
    private final MockWebServer server = new MockWebServer();
    private final ObjectMapper mapper = new ObjectMapper();
    private final CrossEncoderReranker reranker =
            new CrossEncoderReranker(server.url("/v1/rerank").toString(), 2000, mapper);

    private Server grpc;
    private ManagedChannel channel;

    private static <Q, R> ServerServiceDefinition unary(
            MethodDescriptor<Q, R> method, Function<Q, R> respond) {
        return ServerServiceDefinition.builder(method.getServiceName())
                .addMethod(
                        method,
                        ServerCalls.asyncUnaryCall(
                                (request, observer) -> {
                                    observer.onNext(respond.apply(request));
                                    observer.onCompleted();
                                }))
                .build();
    }

    private InternalGrpcClients clients(ServerServiceDefinition... services) throws IOException {
        String name = InProcessServerBuilder.generateName();
        var builder = InProcessServerBuilder.forName(name).directExecutor();
        for (var service : services) builder.addService(service);
        grpc = builder.build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        var clients = mock(InternalGrpcClients.class);
        when(clients.getCatalogServiceStub())
                .thenReturn(CatalogServiceGrpc.newBlockingStub(channel));
        when(clients.getRecommendationServiceStub())
                .thenReturn(RecommendationServiceGrpc.newBlockingStub(channel));
        when(clients.getTrendServiceStub()).thenReturn(TrendServiceGrpc.newBlockingStub(channel));
        when(clients.getGraphServiceStub()).thenReturn(GraphServiceGrpc.newBlockingStub(channel));
        return clients;
    }

    @AfterEach
    void close() throws IOException {
        if (channel != null) channel.shutdownNow();
        if (grpc != null) grpc.shutdownNow();
        server.shutdown();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RERANKER_TEST_URL", matches = ".+")
    void realServicePromotesRelevantTechnology() {
        var live = new CrossEncoderReranker(System.getenv("RERANKER_TEST_URL"), 3000, mapper);
        var hit =
                live.top("container orchestration", List.of("TensorFlow", "Kubernetes"), s -> s, 1)
                        .getFirst();
        assertThat(hit.item()).isEqualTo("Kubernetes");
        assertThat(hit.score()).isNotNull();
    }

    @Test
    void stableTiesAndOriginalOrderOnBadResponses() {
        var names = List.of("A", "B", "C");
        server.enqueue(new MockResponse().setBody("{\"scores\":[-1,3,3]}"));
        assertThat(reranker.top("q", names, s -> s, 2))
                .containsExactly(new Hit<>("B", 3d), new Hit<>("C", 3d));
        for (String body :
                List.of(
                        "",
                        "invalid",
                        "{}",
                        "{\"scores\":[1,2]}",
                        "{\"scores\":[0,3,null]}",
                        "{\"scores\":[1,2,1e999]}")) {
            server.enqueue(new MockResponse().setBody(body));
            assertThat(reranker.top("q", names, s -> s, 2))
                    .containsExactly(new Hit<>("A", null), new Hit<>("B", null));
        }
        server.enqueue(new MockResponse().setResponseCode(503));
        assertThat(reranker.top("q", names, s -> s, 1)).containsExactly(new Hit<>("A", null));
    }

    @Test
    void timeoutAndMissingConfigurationAreSafe() {
        assertThat(new CrossEncoderReranker("", 100, mapper).eligible("q", 1)).isFalse();
        assertThat(reranker.eligible("  ", 10)).isFalse();
        assertThat(reranker.eligible("q", 51)).isFalse();
        assertThat(reranker.eligible("q", 0)).isFalse();
        assertThat(reranker.eligible("a".repeat(513), 10)).isFalse();
        var slow = new CrossEncoderReranker(server.url("/").toString(), 50, mapper);
        server.enqueue(
                new MockResponse()
                        .setHeadersDelay(250, TimeUnit.MILLISECONDS)
                        .setBody("{\"scores\":[0,3]}"));
        assertThat(slow.top("q", List.of("A", "B"), s -> s, 1))
                .containsExactly(new Hit<>("A", null));
    }

    @Test
    void discoverUsesWiderPoolButHydratesSelectedResultsAndPreservesBaseScore() throws Exception {
        var contexts = mock(RequestContextFactory.class);
        when(contexts.create()).thenReturn(RequestContext.getDefaultInstance());
        Entity first = Entity.newBuilder().setId("a").setCanonicalName("TensorFlow").build();
        Entity second = Entity.newBuilder().setId("b").setCanonicalName("Kubernetes").build();
        var clients =
                clients(
                        unary(
                                RecommendationServiceGrpc.getDiscoverTechnologiesMethod(),
                                req -> {
                                    assertThat(req.getLimit()).isEqualTo(50);
                                    return DiscoverTechnologiesResponse.newBuilder()
                                            .addRecommendations(
                                                    Recommendation.newBuilder()
                                                            .setEntityId("a")
                                                            .setRank(1)
                                                            .setScore(.75f))
                                            .addRecommendations(
                                                    Recommendation.newBuilder()
                                                            .setEntityId("b")
                                                            .setRank(2)
                                                            .setScore(.25f))
                                            .build();
                                }),
                        unary(
                                CatalogServiceGrpc.getBatchGetEntitiesMethod(),
                                req ->
                                        BatchEntityResponse.newBuilder()
                                                .addEntities(second)
                                                .addEntities(first)
                                                .build()),
                        unary(
                                TrendServiceGrpc.getBatchGetTrendSummaryMethod(),
                                req -> {
                                    assertThat(req.getEntityIdsList()).containsExactly("b");
                                    return BatchGetTrendSummaryResponse.getDefaultInstance();
                                }),
                        unary(
                                GraphServiceGrpc.getBatchGetGraphSummaryMethod(),
                                req -> BatchGetGraphSummaryResponse.getDefaultInstance()));
        server.enqueue(new MockResponse().setBody("{\"scores\":[-1,4]}"));
        var result =
                new DiscoverTechnologiesDatafetcher(clients, contexts, reranker)
                        .discoverTechnologies(
                                Map.of("query", "containers", "limit", 1, "rerank", true));
        assertThat(result.getItems()).hasSize(1);
        var hit = result.getItems().getFirst();
        assertThat(hit.getTechnology().getId()).isEqualTo("b");
        assertThat(hit.getScore()).isEqualTo(.25);
        assertThat(hit.getRank()).isEqualTo(1);
        assertThat(hit.getRerankScore()).isEqualTo(4d);
        assertThat(mapper.readTree(server.takeRequest().getBody().readUtf8()))
                .isEqualTo(
                        mapper.readTree(
                                "{\"query\":\"containers\",\"names\":[\"TensorFlow\",\"Kubernetes\"]}"));
    }

    @Test
    void searchPreservesExactLookupsAndTotalCount() throws IOException {
        var contexts = mock(RequestContextFactory.class);
        when(contexts.create()).thenReturn(RequestContext.getDefaultInstance());
        var clients =
                clients(
                        unary(
                                CatalogServiceGrpc.getSearchEntitiesMethod(),
                                req -> {
                                    assertThat(req.getLimit()).isEqualTo(50);
                                    return SearchEntitiesResponse.newBuilder()
                                            .addResults(
                                                    SearchHit.newBuilder()
                                                            .setEntity(
                                                                    Entity.newBuilder()
                                                                            .setId("a")
                                                                            .setCanonicalName("A"))
                                                            .setLexicalScore(
                                                                    req.getQuery().equals("alias")
                                                                            ? .9f
                                                                            : .5f))
                                            .addResults(
                                                    SearchHit.newBuilder()
                                                            .setEntity(
                                                                    Entity.newBuilder()
                                                                            .setId("b")
                                                                            .setCanonicalName("B")))
                                            .setTotalCount(72)
                                            .build();
                                }));
        var fetcher = new SearchTechnologiesDatafetcher(clients, contexts, reranker);
        var exact = fetcher.searchTechnologies("alias", 1, true);
        assertThat(exact.getItems()).hasSize(1);
        assertThat(exact.getItems().getFirst().getTechnology().getId()).isEqualTo("a");
        assertThat(server.getRequestCount()).isZero();
        server.enqueue(new MockResponse().setBody("{\"scores\":[0,4]}"));
        var result = fetcher.searchTechnologies("q", 1, true);
        assertThat(result.getTotalCount()).isEqualTo(72);
        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().getFirst().getTechnology().getId()).isEqualTo("b");
        assertThat(result.getItems().getFirst().getRerankScore()).isEqualTo(4d);
    }

    @Test
    void blendMovesCloseCallsButKeepsClearLeads() {
        var first = Map.of("A", 1.0, "B", 0.95, "C", 0.1);
        server.enqueue(new MockResponse().setBody("{\"scores\":[-4,2,9]}"));
        // C has the best logit by far, yet trails A by more than the model may move it.
        assertThat(reranker.blend("q", List.of("A", "B", "C"), s -> s, first::get, 3))
                .containsExactly(new Hit<>("B", 2d), new Hit<>("A", -4d), new Hit<>("C", 9d));
        server.enqueue(new MockResponse().setBody("{\"scores\":[5,5,5]}"));
        assertThat(reranker.blend("q", List.of("C", "B", "A"), s -> s, first::get, 2))
                .extracting(Hit::item)
                .containsExactly("A", "B");
        server.enqueue(new MockResponse().setResponseCode(503));
        assertThat(reranker.blend("q", List.of("C", "A"), s -> s, first::get, 2))
                .containsExactly(new Hit<>("C", null), new Hit<>("A", null));
    }

    @Test
    void describeFitsTheServiceLimit() {
        assertThat(CrossEncoderReranker.describe("A", "does things")).isEqualTo("A: does things");
        assertThat(CrossEncoderReranker.describe("A", " ")).isEqualTo("A");
        assertThat(CrossEncoderReranker.describe("A", "x".repeat(300))).hasSize(256);
    }

    @Test
    void searchAsksWhatTheCatalogSuggestsAndSendsDescriptions() throws Exception {
        var contexts = mock(RequestContextFactory.class);
        when(contexts.create()).thenReturn(RequestContext.getDefaultInstance());
        var clients =
                clients(
                        unary(
                                CatalogServiceGrpc.getSearchEntitiesMethod(),
                                req -> {
                                    assertThat(req.getIncludeSemantic()).isTrue();
                                    return SearchEntitiesResponse.newBuilder()
                                            .setRerankQuery("runs nightly jobs")
                                            .addResults(hit("a", "A", "word games", .9f))
                                            .addResults(hit("b", "B", "runs jobs", .85f))
                                            .setTotalCount(2)
                                            .build();
                                }));
        server.enqueue(new MockResponse().setBody("{\"scores\":[-3,3]}"));
        var result =
                new SearchTechnologiesDatafetcher(clients, contexts, reranker)
                        .searchTechnologies("Foo alternative", 1, true);
        assertThat(result.getItems().getFirst().getTechnology().getId()).isEqualTo("b");
        assertThat(mapper.readTree(server.takeRequest().getBody().readUtf8()))
                .isEqualTo(
                        mapper.readTree(
                                "{\"query\":\"runs nightly jobs\","
                                        + "\"names\":[\"A: word games\",\"B: runs jobs\"]}"));
    }

    private static SearchHit hit(String id, String name, String description, float score) {
        return SearchHit.newBuilder()
                .setEntity(
                        Entity.newBuilder()
                                .setId(id)
                                .setCanonicalName(name)
                                .setDescription(description))
                .setRetrievalScore(score)
                .build();
    }
}
