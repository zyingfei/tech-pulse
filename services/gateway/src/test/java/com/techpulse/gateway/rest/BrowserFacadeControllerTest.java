package com.techpulse.gateway.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.Application;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserConfigResponse;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchResponse;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.graph.Adjacency;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.registry.ReasonRef;
import com.techpulse.proto.registry.RelationRef;
import com.techpulse.proto.streaming.RecordUserEventRequest;
import com.techpulse.proto.streaming.RecordUserEventResponse;
import com.techpulse.proto.streaming.StreamingSignalServiceGrpc;
import io.grpc.Status;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@SpringBootTest(
        classes = Application.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "grpc.server.port=0",
            // These controller tests cover the legacy inference path.
            // ADR-0005 linking is feature-flagged off here so the mocked
            // alias dictionary + grpc stubs don't have to supply the richer
            // candidate data the linker expects. Dedicated
            // EntityLinkingServiceTest + BrowserFacadeServiceTest cover
            // the new flow.
            "techpulse.browser.linking.enabled=false"
        })
class BrowserFacadeControllerTest {

    @LocalServerPort private int port;

    @Autowired private ObjectMapper objectMapper;

    @Autowired private TestRestTemplate restTemplate;

    @MockBean private InternalGrpcClients internalGrpcClients;

    private ManagedChannel channel;
    private Server server;
    private final List<RecordUserEventRequest> recordedEvents = new ArrayList<>();
    private DiscoverTechnologiesResponse recommendationResponse;
    private boolean recommendationServiceFails;
    private Status recommendationServiceFailureStatus;

    @BeforeEach
    void setUp() throws Exception {
        recordedEvents.clear();
        recommendationResponse = DiscoverTechnologiesResponse.getDefaultInstance();
        recommendationServiceFails = false;
        recommendationServiceFailureStatus = Status.UNAVAILABLE;

        Map<String, Entity> entities =
                Map.of(
                        "postgres",
                                entity(
                                        "postgres",
                                        "PostgreSQL",
                                        "Relational database",
                                        "https://www.postgresql.org",
                                        ""),
                        "kafka",
                                entity(
                                        "kafka",
                                        "Kafka",
                                        "Distributed event streaming platform",
                                        "https://kafka.apache.org",
                                        ""),
                        "react",
                                entity(
                                        "react",
                                        "React",
                                        "UI library for building interfaces",
                                        "https://react.dev",
                                        ""),
                        "mysql",
                                entity(
                                        "mysql",
                                        "MySQL",
                                        "Open source relational database",
                                        "https://www.mysql.com",
                                        ""),
                        "zookeeper",
                                entity(
                                        "zookeeper",
                                        "ZooKeeper",
                                        "Distributed coordination service",
                                        "https://zookeeper.apache.org",
                                        ""),
                        "timescaledb",
                                entity(
                                        "timescaledb",
                                        "TimescaleDB",
                                        "Time-series extension for PostgreSQL",
                                        "https://www.timescale.com",
                                        ""));

        String serverName = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(serverName)
                        .directExecutor()
                        .addService(
                                new CatalogServiceGrpc.CatalogServiceImplBase() {
                                    @Override
                                    public void resolveAlias(
                                            ResolveAliasRequest request,
                                            StreamObserver<ResolveAliasResponse> responseObserver) {
                                        String alias = request.getAlias().toLowerCase(Locale.ROOT);
                                        String canonicalId =
                                                switch (alias) {
                                                    case "postgres", "postgresql" -> "postgres";
                                                    case "kafka" -> "kafka";
                                                    case "react" -> "react";
                                                    default -> "";
                                                };
                                        responseObserver.onNext(
                                                ResolveAliasResponse.newBuilder()
                                                        .setCanonicalId(canonicalId)
                                                        .setFound(!canonicalId.isBlank())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }

                                    @Override
                                    public void batchGetEntities(
                                            BatchGetEntitiesRequest request,
                                            StreamObserver<BatchEntityResponse> responseObserver) {
                                        BatchEntityResponse.Builder response = BatchEntityResponse.newBuilder();
                                        for (String id : request.getIdsList()) {
                                            Entity entity = entities.get(id);
                                            if (entity != null) {
                                                response.addEntities(entity);
                                            }
                                        }
                                        responseObserver.onNext(response.build());
                                        responseObserver.onCompleted();
                                    }

                                    @Override
                                    public void searchEntities(
                                            SearchEntitiesRequest request,
                                            StreamObserver<SearchEntitiesResponse> responseObserver) {
                                        String query = request.getQuery().toLowerCase(Locale.ROOT);
                                        SearchEntitiesResponse.Builder response = SearchEntitiesResponse.newBuilder();
                                        if (query.contains("postgres")) {
                                            response.addResults(searchHit(entities.get("postgres"), 1.0f, 0.9f));
                                        }
                                        if (query.contains("kafka")) {
                                            response.addResults(searchHit(entities.get("kafka"), 0.95f, 0.7f));
                                        }
                                        if (query.contains("react")) {
                                            response.addResults(searchHit(entities.get("react"), 0.9f, 0.8f));
                                        }
                                        response.setTotalCount(response.getResultsCount());
                                        responseObserver.onNext(response.build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .addService(
                                new GraphServiceGrpc.GraphServiceImplBase() {
                                    @Override
                                    public void getRelatedTechnologies(
                                            GetRelatedTechnologiesRequest request,
                                            StreamObserver<GetRelatedTechnologiesResponse> responseObserver) {
                                        GetRelatedTechnologiesResponse.Builder response =
                                                GetRelatedTechnologiesResponse.newBuilder();
                                        if ("postgres".equals(request.getEntityId())) {
                                            response.addRelated(adjacency("mysql", "alternative_to", 0.82f));
                                        }
                                        if ("kafka".equals(request.getEntityId())) {
                                            response.addRelated(adjacency("zookeeper", "used_with", 0.77f));
                                        }
                                        if ("react".equals(request.getEntityId())) {
                                            response.addRelated(adjacency("mysql", "mentioned_with", 0.32f));
                                        }
                                        responseObserver.onNext(response.build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .addService(
                                new com.techpulse.proto.recommendation.RecommendationServiceGrpc
                                        .RecommendationServiceImplBase() {
                                    @Override
                                    public void discoverTechnologies(
                                            DiscoverTechnologiesRequest request,
                                            StreamObserver<DiscoverTechnologiesResponse> responseObserver) {
                                        if (recommendationServiceFails) {
                                            responseObserver.onError(
                                                    recommendationServiceFailureStatus
                                                            .withDescription("recommendation degraded")
                                                            .asRuntimeException());
                                            return;
                                        }
                                        responseObserver.onNext(recommendationResponse);
                                        responseObserver.onCompleted();
                                    }
                                })
                        .addService(
                                new StreamingSignalServiceGrpc.StreamingSignalServiceImplBase() {
                                    @Override
                                    public void recordUserEvent(
                                            RecordUserEventRequest request,
                                            StreamObserver<RecordUserEventResponse> responseObserver) {
                                        recordedEvents.add(request);
                                        responseObserver.onNext(
                                                RecordUserEventResponse.newBuilder()
                                                        .setEventId("evt-" + recordedEvents.size())
                                                        .setStatus("accepted")
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();

        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();

        when(internalGrpcClients.getCatalogServiceStub())
                .thenReturn(CatalogServiceGrpc.newBlockingStub(channel));
        when(internalGrpcClients.getGraphServiceStub())
                .thenReturn(GraphServiceGrpc.newBlockingStub(channel));
        when(internalGrpcClients.getRecommendationServiceStub())
                .thenReturn(
                        com.techpulse.proto.recommendation.RecommendationServiceGrpc
                                .newBlockingStub(channel));
        when(internalGrpcClients.getStreamingSignalServiceStub())
                .thenReturn(StreamingSignalServiceGrpc.newBlockingStub(channel));
    }

    @AfterEach
    void tearDown() {
        if (channel != null) {
            channel.shutdownNow();
        }
        if (server != null) {
            server.shutdownNow();
        }
    }

    @Test
    void configReturnsBrowserContract() {
        ResponseEntity<BrowserConfigResponse> response =
                restTemplate.getForEntity(uri("/api/browser/config"), BrowserConfigResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().userExcludedDomains()).isEmpty();
        assertThat(response.getBody().extractionDefaults().visibleTextMaxChars()).isEqualTo(40000);
        assertThat(response.getBody().extractionDefaults().selectedTextMaxChars()).isEqualTo(5000);
        assertThat(response.getBody().features().debug()).isFalse();
    }

    @Test
    void annotatePageReturnsRenderableBrowserPayload() {
        recommendationResponse =
                recommendationResponse(
                        "baseline-linear-browser-v1",
                        recommendation("timescaledb", 0.91f, "semantic_match", "graph_proximity"),
                        recommendation("mysql", 0.76f, "adjacent_usage"),
                        recommendation("zookeeper", 0.52f, "co_deployment"));

        Map<String, Object> body =
                Map.of(
                        "visitorId",
                                "visitor-1",
                        "sessionId",
                                "session-1",
                        "tabSessionId",
                                "tab-session-1",
                        "snapshot",
                                Map.of(
                                        "url",
                                                "https://example.com/postgres-kafka-react",
                                        "canonicalUrl",
                                                "https://example.com/postgres-kafka-react",
                                        "domain",
                                                "example.com",
                                        "title",
                                                "Postgres Kafka React stack",
                                        "visibleText",
                                                "We use Postgres and Kafka with React in production.",
                                        "headings",
                                                List.of(
                                                        Map.of(
                                                                "level",
                                                                        1,
                                                                "text",
                                                                        "React on Kafka with Postgres")),
                                        "links",
                                                List.of(),
                                        "selectedText",
                                                "Postgres Kafka React",
                                        "contentHash",
                                                "hash-1",
                                        "extractionMeta",
                                                Map.of(
                                                        "visibleTextLength",
                                                                53,
                                                        "selectedTextLength",
                                                                21,
                                                        "headingsCollected",
                                                                1,
                                                        "linksCollected",
                                                                0,
                                                        "visibleTextTruncated",
                                                                false,
                                                        "selectedTextTruncated",
                                                                false,
                                                        "headingsTruncated",
                                                                false,
                                                        "linksTruncated",
                                                                false)));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<Map> response =
                restTemplate.postForEntity(
                        uri("/api/browser/annotate-page"), new HttpEntity<>(body, headers), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsKeys("recommendations", "metadata");
        assertThat(response.getBody().get("headStatus")).isEqualTo("complete");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pageEntities =
                (List<Map<String, Object>>) response.getBody().get("pageEntities");
        assertThat(pageEntities)
                .extracting(item -> item.get("id"))
                .contains("postgres", "kafka", "react");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> alternatives =
                (List<Map<String, Object>>) response.getBody().get("alternatives");
        assertThat(alternatives).extracting(item -> item.get("id")).contains("mysql");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> graphRelations =
                (List<Map<String, Object>>) response.getBody().get("graphRelations");
        assertThat(graphRelations).extracting(item -> item.get("to")).contains("ZooKeeper");
        assertThat(graphRelations).allSatisfy(item -> assertThat(item).containsKeys("reasonCode", "rerankedScore"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bridgeSuggestions =
                (List<Map<String, Object>>) response.getBody().get("bridgeSuggestions");
        assertThat(bridgeSuggestions).extracting(item -> item.get("id")).contains("timescaledb");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> memoryRecall =
                (List<Map<String, Object>>) response.getBody().get("memoryRecall");
        assertThat(memoryRecall).isEmpty();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recommendations =
                (List<Map<String, Object>>) response.getBody().get("recommendations");
        assertThat(recommendations).hasSize(3);
        assertThat(recommendations)
                .extracting(item -> item.get("entityId"))
                .containsExactly("timescaledb", "mysql", "zookeeper");
        assertThat(recommendations)
                .extracting(item -> item.get("canonicalName"))
                .containsExactly("TimescaleDB", "MySQL", "ZooKeeper");
        assertThat((List<String>) recommendations.get(0).get("reasonCodes"))
                .containsExactly("semantic_match", "graph_proximity");
        assertThat((List<String>) recommendations.get(1).get("reasonCodes"))
                .containsExactly("adjacent_usage");
        assertThat((List<String>) recommendations.get(2).get("reasonCodes"))
                .containsExactly("co_deployment");
        assertThat(((Number) recommendations.get(0).get("score")).doubleValue()).isBetween(0.909d, 0.911d);
        assertThat(((Number) recommendations.get(1).get("score")).doubleValue()).isBetween(0.759d, 0.761d);
        assertThat(((Number) recommendations.get(2).get("score")).doubleValue()).isBetween(0.519d, 0.521d);

        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) response.getBody().get("metadata");
        assertThat(metadata.get("requestId"))
                .isInstanceOf(String.class)
                .asString()
                .matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
        assertThat(metadata.get("generatedAt")).isInstanceOf(String.class);
        OffsetDateTime.parse((String) metadata.get("generatedAt"));
        assertThat(metadata.get("surfaceScope")).isEqualTo("browser_sidepanel");
        assertThat(metadata.get("modelFamily")).isEqualTo("browser_ranker");
        assertThat(metadata.get("modelVersion")).isEqualTo("baseline-linear-browser-v1");
        assertThat(metadata.get("scorerFallback")).isEqualTo(false);
    }

    @Test
    void eventsBatchRoutesExtensionEventsThroughStreamingSignal() {
        Map<String, Object> body =
                Map.of(
                        "events",
                                List.of(
                                        Map.of(
                                                "eventId",
                                                        "evt-1",
                                                "type",
                                                        "entity_click",
                                                "occurredAt",
                                                        "2026-04-22T19:30:00Z",
                                                "visitorId",
                                                        "visitor-1",
                                                "sessionId",
                                                        "session-1",
                                                "tabSessionId",
                                                        "tab-session-1",
                                                "tabId",
                                                        7,
                                                "pageUrl",
                                                        "https://example.com/postgres-kafka-react",
                                                "payload",
                                                        Map.of(
                                                                "cardId",
                                                                        "postgres",
                                                                "source",
                                                                        "pageEntities"))));

        ResponseEntity<Map> response =
                restTemplate.postForEntity(uri("/api/browser/events:batch"), body, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("accepted")).isEqualTo(1);
        assertThat(recordedEvents).hasSize(1);
        assertThat(recordedEvents.get(0).getEvent().getSource()).isEqualTo("extension");
        assertThat(recordedEvents.get(0).getEvent().getEntityId()).isEqualTo("postgres");
        assertThat(recordedEvents.get(0).getEvent().getEventType()).isEqualTo("entity_click");
        assertThat(recordedEvents.get(0).getEvent().getPayloadJson()).contains("\"eventId\":\"evt-1\"");
    }

    @Test
    void causalEventsWithoutRequestIdAreAcceptedWhenFlagIsOff() {
        Map<String, Object> body =
                Map.of(
                        "events",
                                List.of(
                                        Map.of(
                                                "eventId",
                                                        "evt-causal-off",
                                                "type",
                                                        "search_link_click",
                                                "occurredAt",
                                                        "2026-04-22T19:30:00Z",
                                                "visitorId",
                                                        "visitor-1",
                                                "sessionId",
                                                        "session-1",
                                                "tabSessionId",
                                                        "tab-session-1",
                                                "tabId",
                                                        7,
                                                "pageUrl",
                                                        "https://example.com/postgres-kafka-react",
                                                "payload",
                                                        Map.of(
                                                                "cardId",
                                                                        "search:postgres",
                                                                "source",
                                                                        "searchLinks"))));

        ResponseEntity<Map> response =
                restTemplate.postForEntity(uri("/api/browser/events:batch"), body, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("accepted")).isEqualTo(1);
        assertThat(recordedEvents).hasSize(1);
        assertThat(recordedEvents.get(0).getEvent().getEventType()).isEqualTo("search_link_click");
        assertThat(recordedEvents.get(0).getEvent().getRequestId()).isBlank();
    }

    @Test
    void browserEventsBatchResponseSerializesRejectedEventsAsStructuredObjects()
            throws JsonProcessingException {
        BrowserEventsBatchResponse response =
                new BrowserEventsBatchResponse(
                        0,
                        List.of(
                                new BrowserEventsBatchResponse.RejectedEvent(
                                        "evt-123", "requestId_required")));

        String json = objectMapper.writeValueAsString(response);

        assertThat(json)
                .isEqualTo(
                        "{\"accepted\":0,\"rejected\":[{\"eventId\":\"evt-123\",\"reason\":\"requestId_required\"}]}");
    }

    @Test
    void browserEventsBatchResponseRejectsLegacyStringRejectedPayload() {
        assertThatThrownBy(
                        () ->
                                objectMapper.readValue(
                                        "{\"accepted\":0,\"rejected\":[\"legacy-string\"]}",
                                        BrowserEventsBatchResponse.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void annotatePageReturnsEmptyHeadStatusWhenNoMatchesAreFound() {
        Map<String, Object> body =
                Map.of(
                        "visitorId",
                                "visitor-empty",
                        "sessionId",
                                "session-empty",
                        "tabSessionId",
                                "tab-session-empty",
                        "snapshot",
                                Map.of(
                                        "url",
                                                "https://example.com/plain-article",
                                        "canonicalUrl",
                                                "https://example.com/plain-article",
                                        "domain",
                                                "example.com",
                                        "title",
                                                "General engineering notes",
                                        "visibleText",
                                                "This article discusses process and teamwork without naming technologies.",
                                        "headings",
                                                List.of(Map.of("level", 1, "text", "General engineering notes")),
                                        "links",
                                                List.of(),
                                        "selectedText",
                                                "",
                                        "contentHash",
                                                "hash-empty",
                                        "extractionMeta",
                                                Map.of(
                                                        "visibleTextLength",
                                                                71,
                                                        "selectedTextLength",
                                                                0,
                                                        "headingsCollected",
                                                                1,
                                                        "linksCollected",
                                                                0,
                                                        "visibleTextTruncated",
                                                                false,
                                                        "selectedTextTruncated",
                                                                false,
                                                        "headingsTruncated",
                                                                false,
                                                        "linksTruncated",
                                                                false)));

        ResponseEntity<Map> response =
                restTemplate.postForEntity(uri("/api/browser/annotate-page"), body, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("headStatus")).isEqualTo("empty");
        assertThat((List<?>) response.getBody().get("pageEntities")).isEmpty();
    }

    @Test
    void annotatePageResponseIncludesMetadataAndRecommendations() {
        recommendationResponse =
                recommendationResponse(
                        "baseline-linear-browser-v1",
                        recommendation("timescaledb", 0.88f, "semantic_match"),
                        recommendation("mysql", 0.67f, "adjacent_usage"));

        Map<String, Object> body =
                Map.of(
                        "visitorId",
                                "visitor-meta",
                        "sessionId",
                                "session-meta",
                        "tabSessionId",
                                "tab-session-meta",
                        "snapshot",
                                Map.of(
                                        "url",
                                                "https://example.com/postgres",
                                        "canonicalUrl",
                                                "https://example.com/postgres",
                                        "domain",
                                                "example.com",
                                        "title",
                                                "Postgres",
                                        "visibleText",
                                                "Postgres",
                                        "headings",
                                                List.of(),
                                        "links",
                                                List.of(),
                                        "selectedText",
                                                "",
                                        "contentHash",
                                                "hash-meta",
                                        "extractionMeta",
                                                Map.of(
                                                        "visibleTextLength",
                                                                8,
                                                        "selectedTextLength",
                                                                0,
                                                        "headingsCollected",
                                                                0,
                                                        "linksCollected",
                                                                0,
                                                        "visibleTextTruncated",
                                                                false,
                                                        "selectedTextTruncated",
                                                                false,
                                                        "headingsTruncated",
                                                                false,
                                                        "linksTruncated",
                                                                false)));

        ResponseEntity<Map> response =
                restTemplate.postForEntity(uri("/api/browser/annotate-page"), body, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsKeys("recommendations", "metadata");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recommendations =
                (List<Map<String, Object>>) response.getBody().get("recommendations");
        assertThat(recommendations)
                .extracting(item -> item.get("entityId"))
                .containsExactly("timescaledb", "mysql");
        assertThat(recommendations)
                .extracting(item -> item.get("canonicalName"))
                .containsExactly("TimescaleDB", "MySQL");
        assertThat((List<String>) recommendations.get(0).get("reasonCodes"))
                .containsExactly("semantic_match");
        assertThat((List<String>) recommendations.get(1).get("reasonCodes"))
                .containsExactly("adjacent_usage");

        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) response.getBody().get("metadata");
        assertThat(metadata).isNotNull();
        assertThat(metadata.get("requestId"))
                .isInstanceOf(String.class)
                .asString()
                .matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
        assertThat(metadata.get("generatedAt")).isInstanceOf(String.class);
        OffsetDateTime.parse((String) metadata.get("generatedAt"));
        assertThat(metadata.get("surfaceScope")).isEqualTo("browser_sidepanel");
        assertThat(metadata.get("modelFamily")).isEqualTo("browser_ranker");
        assertThat(metadata.get("modelVersion")).isEqualTo("baseline-linear-browser-v1");
        assertThat(metadata.get("scorerFallback")).isEqualTo(false);
    }

    @Test
    void annotatePageFailsOpenOnRecommendationDeadlineExceeded() {
        // §7.1 fail-open breadth: DEADLINE_EXCEEDED is treated the same as UNAVAILABLE —
        // the gateway must not leak a specific gRPC status to the user and must hold the
        // structured degraded contract (empty recommendations, scorerFallback=true,
        // headStatus=partial, HTTP 200, requestId still present).
        recommendationServiceFails = true;
        recommendationServiceFailureStatus = Status.DEADLINE_EXCEEDED;

        ResponseEntity<Map> response =
                restTemplate.postForEntity(
                        uri("/api/browser/annotate-page"),
                        failOpenBreadthSampleBody("deadline-exceeded"),
                        Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("headStatus")).isEqualTo("partial");
        assertThat((List<?>) response.getBody().get("recommendations")).isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) response.getBody().get("metadata");
        assertThat(metadata.get("scorerFallback")).isEqualTo(true);
        assertThat(metadata.get("modelVersion")).isNull();
        assertThat(metadata.get("requestId")).isNotNull();
    }

    @Test
    void annotatePageFailsOpenOnRecommendationInternalError() {
        // §7.1 fail-open breadth: INTERNAL errors from the recommendation service
        // must also degrade gracefully (independent test case per adversarial-review
        // discipline — a shared degraded test would mask code paths that special-case
        // a single status code).
        recommendationServiceFails = true;
        recommendationServiceFailureStatus = Status.INTERNAL;

        ResponseEntity<Map> response =
                restTemplate.postForEntity(
                        uri("/api/browser/annotate-page"),
                        failOpenBreadthSampleBody("internal"),
                        Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("headStatus")).isEqualTo("partial");
        assertThat((List<?>) response.getBody().get("recommendations")).isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) response.getBody().get("metadata");
        assertThat(metadata.get("scorerFallback")).isEqualTo(true);
        assertThat(metadata.get("modelVersion")).isNull();
        assertThat(metadata.get("requestId")).isNotNull();
    }

    @Test
    void annotatePageReturnsEmptyRecommendationsAndPartialHeadStatusWhenRecommendationServiceDegrades() {
        recommendationServiceFails = true;

        Map<String, Object> body =
                Map.of(
                        "visitorId",
                                "visitor-degraded",
                        "sessionId",
                                "session-degraded",
                        "tabSessionId",
                                "tab-session-degraded",
                        "snapshot",
                                Map.of(
                                        "url",
                                                "https://example.com/postgres-kafka-react",
                                        "canonicalUrl",
                                                "https://example.com/postgres-kafka-react",
                                        "domain",
                                                "example.com",
                                        "title",
                                                "Postgres Kafka React stack",
                                        "visibleText",
                                                "We use Postgres and Kafka with React in production.",
                                        "headings",
                                                List.of(
                                                        Map.of(
                                                                "level",
                                                                        1,
                                                                "text",
                                                                        "React on Kafka with Postgres")),
                                        "links",
                                                List.of(),
                                        "selectedText",
                                                "Postgres Kafka React",
                                        "contentHash",
                                                "hash-degraded",
                                        "extractionMeta",
                                                Map.of(
                                                        "visibleTextLength",
                                                                53,
                                                        "selectedTextLength",
                                                                21,
                                                        "headingsCollected",
                                                                1,
                                                        "linksCollected",
                                                                0,
                                                        "visibleTextTruncated",
                                                                false,
                                                        "selectedTextTruncated",
                                                                false,
                                                        "headingsTruncated",
                                                                false,
                                                        "linksTruncated",
                                                                false)));

        ResponseEntity<Map> response =
                restTemplate.postForEntity(uri("/api/browser/annotate-page"), body, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("headStatus")).isEqualTo("partial");
        assertThat((List<?>) response.getBody().get("recommendations")).isEmpty();

        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) response.getBody().get("metadata");
        assertThat(metadata.get("scorerFallback")).isEqualTo(true);
        assertThat(metadata.get("modelVersion")).isNull();
    }

    @Test
    void eventsBatchLeavesCompositeGraphRelationIdsOutOfEntityField() {
        Map<String, Object> body =
                Map.of(
                        "events",
                                List.of(
                                        Map.of(
                                                "eventId",
                                                        "evt-graph",
                                                "type",
                                                        "graph_relation_click",
                                                "occurredAt",
                                                        "2026-04-22T19:30:00Z",
                                                "visitorId",
                                                        "visitor-1",
                                                "sessionId",
                                                        "session-1",
                                                "tabSessionId",
                                                        "tab-session-1",
                                                "tabId",
                                                        7,
                                                "pageUrl",
                                                        "https://example.com/postgres-kafka-react",
                                                "payload",
                                                        Map.of(
                                                                "cardId",
                                                                        "postgres|zookeeper|used_with",
                                                                "source",
                                                                        "graphRelations")),
                                        Map.of(
                                                "eventId",
                                                        "evt-search",
                                                "type",
                                                        "search_link_click",
                                                "occurredAt",
                                                        "2026-04-22T19:31:00Z",
                                                "visitorId",
                                                        "visitor-1",
                                                "sessionId",
                                                        "session-1",
                                                "tabSessionId",
                                                        "tab-session-1",
                                                "tabId",
                                                        7,
                                                "pageUrl",
                                                        "https://example.com/postgres-kafka-react",
                                                "payload",
                                                        Map.of(
                                                                "cardId",
                                                                        "search:postgres",
                                                                "source",
                                                                        "searchLinks"))));

        ResponseEntity<Map> response =
                restTemplate.postForEntity(uri("/api/browser/events:batch"), body, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(recordedEvents).hasSize(2);
        assertThat(recordedEvents.get(0).getEvent().getEntityId()).isBlank();
        assertThat(recordedEvents.get(1).getEvent().getEntityId()).isEqualTo("postgres");
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** Minimal but complete annotate-page body used across §7.1 fail-open breadth tests. */
    private static Map<String, Object> failOpenBreadthSampleBody(String tag) {
        return Map.of(
                "visitorId", "visitor-" + tag,
                "sessionId", "session-" + tag,
                "tabSessionId", "tab-session-" + tag,
                "snapshot",
                        Map.of(
                                "url", "https://example.com/" + tag,
                                "canonicalUrl", "https://example.com/" + tag,
                                "domain", "example.com",
                                "title", "Fail-open breadth probe",
                                "visibleText", "We use Postgres and Kafka with React in production.",
                                "headings", List.of(),
                                "links", List.of(),
                                "selectedText", "",
                                "contentHash", "hash-" + tag,
                                "extractionMeta",
                                        Map.of(
                                                "visibleTextLength", 53,
                                                "selectedTextLength", 0,
                                                "headingsCollected", 0,
                                                "linksCollected", 0,
                                                "visibleTextTruncated", false,
                                                "selectedTextTruncated", false,
                                                "headingsTruncated", false,
                                                "linksTruncated", false)));
    }

    private Entity entity(
            String id, String canonicalName, String description, String homepageUrl, String repositoryUrl) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(canonicalName)
                .setDescription(description)
                .setHomepageUrl(homepageUrl)
                .setRepositoryUrl(repositoryUrl)
                .setQualityScore(0.9f)
                .build();
    }

    private static SearchHit searchHit(Entity entity, float lexicalScore, float semanticScore) {
        return SearchHit.newBuilder()
                .setEntity(entity)
                .setLexicalScore(lexicalScore)
                .setSemanticScore(semanticScore)
                .build();
    }

    private static Adjacency adjacency(String targetId, String relationType, float weight) {
        return Adjacency.newBuilder()
                .setToEntityId(targetId)
                .setRelationRef(RelationRef.newBuilder().setKey(relationType).build())
                .setWeight(weight)
                .build();
    }

    private static DiscoverTechnologiesResponse recommendationResponse(
            String activeModelVersion, Recommendation... recommendations) {
        DiscoverTechnologiesResponse.Builder response = DiscoverTechnologiesResponse.newBuilder();
        if (activeModelVersion != null) {
            response.setActiveModelVersion(activeModelVersion);
        }
        for (Recommendation recommendation : recommendations) {
            response.addRecommendations(recommendation);
        }
        return response.build();
    }

    private static Recommendation recommendation(String entityId, float score, String... reasonKeys) {
        Recommendation.Builder recommendation =
                Recommendation.newBuilder().setEntityId(entityId).setScore(score);
        for (String reasonKey : reasonKeys) {
            recommendation.addReasonRefs(ReasonRef.newBuilder().setKey(reasonKey).build());
        }
        return recommendation.build();
    }
}

@SpringBootTest(
        classes = Application.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "grpc.server.port=0",
            "techpulse.browser.events.request-id-required=true",
            "techpulse.browser.linking.enabled=false"
        })
class BrowserFacadeControllerRequestIdRequiredEnabledTest {

    @LocalServerPort private int port;

    @Autowired private TestRestTemplate restTemplate;

    @MockBean private InternalGrpcClients internalGrpcClients;

    private ManagedChannel channel;
    private Server server;
    private final List<RecordUserEventRequest> recordedEvents = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        recordedEvents.clear();

        String serverName = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(serverName)
                        .directExecutor()
                        .addService(
                                new StreamingSignalServiceGrpc.StreamingSignalServiceImplBase() {
                                    @Override
                                    public void recordUserEvent(
                                            RecordUserEventRequest request,
                                            StreamObserver<RecordUserEventResponse> responseObserver) {
                                        recordedEvents.add(request);
                                        responseObserver.onNext(
                                                RecordUserEventResponse.newBuilder()
                                                        .setEventId("evt-" + recordedEvents.size())
                                                        .setStatus("accepted")
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();

        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        when(internalGrpcClients.getStreamingSignalServiceStub())
                .thenReturn(StreamingSignalServiceGrpc.newBlockingStub(channel));
    }

    @AfterEach
    void tearDown() {
        if (channel != null) {
            channel.shutdownNow();
        }
        if (server != null) {
            server.shutdownNow();
        }
    }

    @Test
    void causalEventWithoutRequestIdIsRejectedWhenFlagIsOn() {
        ResponseEntity<BrowserEventsBatchResponse> response =
                restTemplate.postForEntity(
                        uri("/api/browser/events:batch"),
                        eventsBatchRequest(
                                Map.of(
                                        "eventId",
                                                "evt-causal-missing-request-id",
                                        "type",
                                                "card_click",
                                        "occurredAt",
                                                "2026-04-22T19:30:00Z",
                                        "visitorId",
                                                "visitor-1",
                                        "sessionId",
                                                "session-1",
                                        "tabSessionId",
                                                "tab-session-1",
                                        "tabId",
                                                7,
                                        "pageUrl",
                                                "https://example.com/postgres-kafka-react",
                                        "payload",
                                                Map.of(
                                                        "cardId",
                                                                "postgres",
                                                        "source",
                                                                "pageEntities"))),
                        BrowserEventsBatchResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().accepted()).isZero();
        assertThat(response.getBody().rejected())
                .containsExactly(
                        new BrowserEventsBatchResponse.RejectedEvent(
                                "evt-causal-missing-request-id", "requestId_required"));
        assertThat(recordedEvents).isEmpty();
    }

    @Test
    void causalEventWithRequestIdIsAcceptedAndForwardedWhenFlagIsOn() {
        ResponseEntity<BrowserEventsBatchResponse> response =
                restTemplate.postForEntity(
                        uri("/api/browser/events:batch"),
                        eventsBatchRequest(
                                Map.of(
                                        "eventId",
                                                "evt-causal-with-request-id",
                                        "type",
                                                "card_click",
                                        "occurredAt",
                                                "2026-04-22T19:30:00Z",
                                        "visitorId",
                                                "visitor-1",
                                        "sessionId",
                                                "session-1",
                                        "tabSessionId",
                                                "tab-session-1",
                                        "tabId",
                                                7,
                                        "pageUrl",
                                                "https://example.com/postgres-kafka-react",
                                        "payload",
                                                Map.of(
                                                        "cardId",
                                                                "postgres",
                                                        "source",
                                                                "pageEntities"),
                                        "requestId",
                                                "req-123")),
                        BrowserEventsBatchResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().accepted()).isEqualTo(1);
        assertThat(response.getBody().rejected()).isEmpty();
        assertThat(recordedEvents).hasSize(1);
        assertThat(recordedEvents.get(0).getEvent().getRequestId()).isEqualTo("req-123");
    }

    @Test
    void nonCausalEventWithoutRequestIdIsAcceptedWhenFlagIsOn() {
        ResponseEntity<BrowserEventsBatchResponse> response =
                restTemplate.postForEntity(
                        uri("/api/browser/events:batch"),
                        eventsBatchRequest(
                                Map.of(
                                        "eventId",
                                                "evt-non-causal",
                                        "type",
                                                "settings_changed",
                                        "occurredAt",
                                                "2026-04-22T19:30:00Z",
                                        "visitorId",
                                                "visitor-1",
                                        "sessionId",
                                                "session-1",
                                        "tabSessionId",
                                                "tab-session-1",
                                        "tabId",
                                                7,
                                        "pageUrl",
                                                "https://example.com/settings",
                                        "payload",
                                                Map.of("setting", "compact-cards"))),
                        BrowserEventsBatchResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().accepted()).isEqualTo(1);
        assertThat(response.getBody().rejected()).isEmpty();
        assertThat(recordedEvents).hasSize(1);
        assertThat(recordedEvents.get(0).getEvent().getRequestId()).isBlank();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private Map<String, Object> eventsBatchRequest(Map<String, Object> event) {
        return Map.of("events", List.of(event));
    }
}
