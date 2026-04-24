package com.techpulse.gateway.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meilisearch.sdk.Client;
import com.meilisearch.sdk.Index;
import com.meilisearch.sdk.SearchRequest;
import com.meilisearch.sdk.model.Searchable;
import com.techpulse.gateway.browser.BrowserFacadeProperties.BridgeSurfaceProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.CorroborationProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.DenseRetrievalProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.browser.extraction.MeiliAcExtractionStrategy;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.browser.extraction.TokenFrequencyExtractionStrategy;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.gateway.rest.dto.BrowserAnnotationResponse;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEmbeddingsRequest;
import com.techpulse.proto.catalog.BatchGetEmbeddingsResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.EmbedTextRequest;
import com.techpulse.proto.catalog.EmbedTextResponse;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import com.techpulse.proto.catalog.FindEntitiesByTextRequest;
import com.techpulse.proto.catalog.FindEntitiesByTextResponse;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.Adjacency;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import com.techpulse.proto.registry.RelationRef;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.ahocorasick.trie.Trie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class BrowserFacadeServiceTest {

    @Test
    void inferEntities_tokenFrequencyStrategy_reproducesExistingBehavior_onBenignInput()
            throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(postgres.getId(), postgres),
                        request -> {
                            SearchEntitiesResponse.Builder response =
                                    SearchEntitiesResponse.newBuilder();
                            if (request.getQuery().toLowerCase().contains("postgres")) {
                                response.addResults(searchHit(postgres, 1.0f, 0.8f));
                            }
                            return response.setTotalCount(response.getResultsCount()).build();
                        },
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeProperties properties = properties("token_frequency", false);
            TokenFrequencyExtractionStrategy strategy =
                    new TokenFrequencyExtractionStrategy(grpcClients, properties);
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of("token_frequency", strategy),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL guide")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .contains("postgres");
        }
    }

    @Test
    void inferEntities_meiliAcStrategy_hnItemPage_producesNoStopwordAnchors() throws Exception {
        Entity cloud = entity("aws_cloud_services", "AWS Cloud Services", "Cloud platform");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(cloud.getId(), cloud),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();

            Client client = mock(Client.class);
            Index index = mock(Index.class);
            Searchable searchable = mock(Searchable.class);
            when(client.index("technologies")).thenReturn(index);
            when(index.search(any(SearchRequest.class))).thenReturn(searchable);
            when(searchable.getHits()).thenReturn(new ArrayList<>());

            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            Trie trie =
                    Trie.builder()
                            .ignoreCase()
                            .onlyWholeWords()
                            .ignoreOverlaps()
                            .addKeyword("cloud")
                            .build();
            when(dictionary.bodyTrie()).thenReturn(trie);
            when(dictionary.titleHeadingTrie()).thenReturn(trie);
            when(dictionary.patternToEntityId()).thenReturn(Map.of("cloud", "aws_cloud_services"));

            BrowserFacadeProperties properties = properties("meili_ac", false);
            MeiliAcExtractionStrategy strategy =
                    new MeiliAcExtractionStrategy(properties, dictionary, client);
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "meili_ac",
                                    strategy,
                                    "token_frequency",
                                    new TokenFrequencyExtractionStrategy(
                                            grpcClients, properties("token_frequency", false))),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(
                            request(
                                    new BrowserAnnotateRequest.PageSnapshot(
                                            "https://news.ycombinator.com/item?id=47872324",
                                            "https://news.ycombinator.com/item?id=47872324",
                                            "news.ycombinator.com",
                                            "I am building a cloud | Hacker News",
                                            "This is a long thread with comments about how I am doing this with friends and with more context around a cloud setup.",
                                            List.of(
                                                    new BrowserAnnotateRequest.PageHeading(
                                                            1, "Cloud migration notes")),
                                            List.of(),
                                            "",
                                            "hash-hn",
                                            null)));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .contains("aws_cloud_services");
            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::label)
                    .doesNotContain("Is", "With");
        }
    }

    @Test
    void inferEntities_meiliAcStrategy_meilisearchUnreachable_fallsBackToAcOnly() throws Exception {
        Entity cloud = entity("aws_cloud_services", "AWS Cloud Services", "Cloud platform");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(cloud.getId(), cloud),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();

            Client client = mock(Client.class);
            Index index = mock(Index.class);
            when(client.index("technologies")).thenReturn(index);
            when(index.search(any(SearchRequest.class))).thenThrow(new RuntimeException("timeout"));

            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            Trie trie =
                    Trie.builder()
                            .ignoreCase()
                            .onlyWholeWords()
                            .ignoreOverlaps()
                            .addKeyword("cloud")
                            .build();
            when(dictionary.bodyTrie()).thenReturn(trie);
            when(dictionary.titleHeadingTrie()).thenReturn(trie);
            when(dictionary.patternToEntityId()).thenReturn(Map.of("cloud", "aws_cloud_services"));

            BrowserFacadeProperties properties = properties("meili_ac", false);
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "meili_ac",
                                    new MeiliAcExtractionStrategy(properties, dictionary, client),
                                    "token_frequency",
                                    new TokenFrequencyExtractionStrategy(
                                            grpcClients, properties("token_frequency", false))),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("Cloud migration")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .contains("aws_cloud_services");
        }
    }

    @Test
    void graphRelationsBoostCoOccurringTargetsAndResortWithoutFiltering() throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        Entity kafka = entity("kafka", "Kafka", "Streaming platform");
        Entity zookeeper = entity("zookeeper", "ZooKeeper", "Coordination service");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(
                                postgres.getId(), postgres,
                                kafka.getId(), kafka,
                                zookeeper.getId(), zookeeper),
                        request -> {
                            SearchEntitiesResponse.Builder response =
                                    SearchEntitiesResponse.newBuilder();
                            String query = request.getQuery().toLowerCase();
                            if (query.contains("postgres")) {
                                response.addResults(searchHit(postgres, 1.0f, 0.8f));
                            }
                            if (query.contains("kafka")) {
                                response.addResults(searchHit(kafka, 0.9f, 0.75f));
                            }
                            return response.setTotalCount(response.getResultsCount()).build();
                        },
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build(),
                        request -> {
                            if (!"postgres".equals(request.getEntityId())) {
                                return GetRelatedTechnologiesResponse.getDefaultInstance();
                            }
                            return GetRelatedTechnologiesResponse.newBuilder()
                                    .addRelated(adjacency("zookeeper", "used_with", 0.55f))
                                    .addRelated(adjacency("kafka", "used_with", 0.40f))
                                    .build();
                        })) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeProperties properties = properties("token_frequency", false);
            TokenFrequencyExtractionStrategy strategy =
                    new TokenFrequencyExtractionStrategy(grpcClients, properties);
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of("token_frequency", strategy),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL Kafka guide")));

            assertThat(response.graphRelations()).hasSize(2);
            assertThat(response.graphRelations())
                    .extracting(BrowserAnnotationResponse.AnnotationRelation::to)
                    .containsExactly("Kafka", "ZooKeeper");
            assertThat(response.graphRelations())
                    .extracting(BrowserAnnotationResponse.AnnotationRelation::reasonCode)
                    .containsExactly("co_occurrence", "graph_only");
            assertThat(response.graphRelations().get(0).rerankedScore())
                    .isCloseTo(0.6d, within(0.0001d));
            assertThat(response.graphRelations().get(1).rerankedScore())
                    .isCloseTo(0.55d, within(0.0001d));
        }
    }

    @Test
    void inferEntities_meiliAcStrategy_bodyOnlyTitleHeadingAlias_isNotPromoted() throws Exception {
        Entity cloud = entity("aws_cloud_services", "AWS Cloud Services", "Cloud platform");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(cloud.getId(), cloud),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();

            Client client = mock(Client.class);
            Index index = mock(Index.class);
            Searchable searchable = mock(Searchable.class);
            when(client.index("technologies")).thenReturn(index);
            when(index.search(any(SearchRequest.class))).thenReturn(searchable);
            when(searchable.getHits()).thenReturn(new ArrayList<>());

            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            when(dictionary.bodyTrie())
                    .thenReturn(
                            Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps().build());
            when(dictionary.titleHeadingTrie())
                    .thenReturn(
                            Trie.builder()
                                    .ignoreCase()
                                    .onlyWholeWords()
                                    .ignoreOverlaps()
                                    .addKeyword("cloud")
                                    .build());
            when(dictionary.patternToEntityId()).thenReturn(Map.of("cloud", "aws_cloud_services"));

            BrowserFacadeProperties properties = properties("meili_ac");
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "meili_ac",
                                    new MeiliAcExtractionStrategy(properties, dictionary, client),
                                    "token_frequency",
                                    new TokenFrequencyExtractionStrategy(
                                            grpcClients, properties("token_frequency"))),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(
                            request(
                                    new BrowserAnnotateRequest.PageSnapshot(
                                            "https://example.com/cloud",
                                            "https://example.com/cloud",
                                            "example.com",
                                            "General article",
                                            "This body mentions cloud several times without any title anchor.",
                                            List.of(),
                                            List.of(),
                                            "",
                                            "hash-body-only",
                                            null)));

            assertThat(response.pageEntities()).isEmpty();
        }
    }

    @Test
    void denseRetrievalShadowModeAddsDebugProvenanceButNotPageEntities() throws Exception {
        Entity qemu = entity("qemu", "QEMU", "Hardware virtualization");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(qemu.getId(), qemu),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build(),
                        request -> GetRelatedTechnologiesResponse.getDefaultInstance(),
                        request -> BatchGetEmbeddingsResponse.getDefaultInstance(),
                        request ->
                                EmbedTextResponse.newBuilder()
                                        .addAllEmbedding(unitEmbedding())
                                        .build(),
                        request ->
                                FindEntitiesByTextResponse.newBuilder()
                                        .addMatches(
                                                EntitySimilarity.newBuilder()
                                                        .setEntityId("qemu")
                                                        .setSimilarity(0.82f)
                                                        .build())
                                        .setModelVersion("all-MiniLM-L6-v2")
                                        .build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties("custom", true),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of("custom", (snapshot, context) -> List.of()),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("MicroVM and hypervisor notes")));

            assertThat(response.pageEntities()).isEmpty();
            assertThat(response.debug()).isNotNull();
            assertThat(response.debug().candidateProvenance()).containsKey("qemu");
            assertThat(response.debug().candidateSources()).containsKey("qemu");
            assertThat(response.debug().candidateProvenance().get("qemu"))
                    .extracting(SignalSource::kind)
                    .containsExactly("dense_text");
        }
    }

    @Test
    void denseRetrievalActiveModePromotesDenseOnlyCandidateThroughTopicFit() throws Exception {
        Entity qemu = entity("qemu", "QEMU", "Hardware virtualization");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(qemu.getId(), qemu),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build(),
                        request -> GetRelatedTechnologiesResponse.getDefaultInstance(),
                        request ->
                                BatchGetEmbeddingsResponse.newBuilder()
                                        .addEmbeddings(entityEmbedding("qemu", 1.0f, 0.0f, 0.0f))
                                        .build(),
                        request ->
                                EmbedTextResponse.newBuilder()
                                        .addAllEmbedding(List.of(1.0f, 0.0f, 0.0f))
                                        .setModelVersion("all-MiniLM-L6-v2")
                                        .build(),
                        request ->
                                FindEntitiesByTextResponse.newBuilder()
                                        .addMatches(
                                                EntitySimilarity.newBuilder()
                                                        .setEntityId("qemu")
                                                        .setSimilarity(0.55f)
                                                        .build())
                                        .setModelVersion("all-MiniLM-L6-v2")
                                        .build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties("custom", false),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(true),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of("custom", (snapshot, context) -> List.of()),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("QEMU virtualization notes")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .contains("qemu");
        }
    }

    @Test
    void denseRetrievalDegradedFallsBackToNonDenseBehavior(CapturedOutput output) throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(postgres.getId(), postgres),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build(),
                        request -> GetRelatedTechnologiesResponse.getDefaultInstance(),
                        request -> BatchGetEmbeddingsResponse.getDefaultInstance(),
                        request -> EmbedTextResponse.getDefaultInstance(),
                        request -> {
                            throw new io.grpc.StatusRuntimeException(Status.DEADLINE_EXCEEDED);
                        })) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties("custom", true),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(true),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of("custom", titleStrategy("postgres", 0.8d)),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL guide")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .containsExactly("postgres");
            assertThat(output.getOut()).contains("degraded=dense_text");
        }
    }

    @Test
    void denseRetrievalDoesNotDoubleCountExistingCandidate() throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(postgres.getId(), postgres),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build(),
                        request -> GetRelatedTechnologiesResponse.getDefaultInstance(),
                        request -> BatchGetEmbeddingsResponse.getDefaultInstance(),
                        request -> EmbedTextResponse.getDefaultInstance(),
                        request ->
                                FindEntitiesByTextResponse.newBuilder()
                                        .addMatches(
                                                EntitySimilarity.newBuilder()
                                                        .setEntityId("postgres")
                                                        .setSimilarity(0.91f)
                                                        .build())
                                        .setModelVersion("all-MiniLM-L6-v2")
                                        .build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties("custom", true),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(true),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of("custom", titleStrategy("postgres", 0.8d)),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL guide")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .containsExactly("postgres");
            assertThat(response.debug().candidateProvenance().get("postgres"))
                    .extracting(SignalSource::kind)
                    .containsExactly("meili_title");
            assertThat(response.debug().candidateSources().get("postgres"))
                    .containsExactly("meili_title");
        }
    }

    @Test
    void nerSidecarShadowModeAddsDebugProvenanceButNotPageEntities() throws Exception {
        Entity kubernetes = entity("kubernetes", "Kubernetes", "Container orchestration");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(kubernetes.getId(), kubernetes),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            when(dictionary.patternToEntityId()).thenReturn(Map.of("kubernetes", "kubernetes"));

            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcFixture.grpcClients(),
                            requestContextFactory(),
                            properties("custom", true),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            nerSidecarProperties(false),
                            defaultBridgeSurfaceProperties(),
                            topicFitService(grpcFixture.grpcClients(), true),
                            new ObjectMapper(),
                            Map.<String, EntityExtractionStrategy>of(
                                    "custom", (snapshot, context) -> List.of()),
                            dictionary,
                            (text, labels) ->
                                    new NerSidecarClient.SpanResponse(
                                            List.of(
                                                    new NerSidecarClient.SpanHit(
                                                            "Kubernetes",
                                                            "container technology",
                                                            0.82d,
                                                            0,
                                                            10)),
                                            false),
                                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("Kubernetes notes")));

            assertThat(response.pageEntities()).isEmpty();
            assertThat(response.debug()).isNotNull();
            assertThat(response.debug().candidateSources().get("kubernetes"))
                    .containsExactly("gliner_span");
        }
    }

    @Test
    void nerSidecarActiveModePromotesAliasMatchedSpanCandidate() throws Exception {
        Entity kubernetes = entity("kubernetes", "Kubernetes", "Container orchestration");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(kubernetes.getId(), kubernetes),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            when(dictionary.patternToEntityId()).thenReturn(Map.of("kubernetes", "kubernetes"));

            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcFixture.grpcClients(),
                            requestContextFactory(),
                            properties("custom", true),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            nerSidecarProperties(true),
                            defaultBridgeSurfaceProperties(),
                            topicFitService(grpcFixture.grpcClients(), true),
                            new ObjectMapper(),
                            Map.<String, EntityExtractionStrategy>of(
                                    "custom", (snapshot, context) -> List.of()),
                            dictionary,
                            (text, labels) ->
                                    new NerSidecarClient.SpanResponse(
                                            List.of(
                                                    new NerSidecarClient.SpanHit(
                                                            "Kubernetes",
                                                            "container technology",
                                                            0.82d,
                                                            0,
                                                            10)),
                                            false),
                                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("Kubernetes notes")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .containsExactly("kubernetes");
            assertThat(response.debug().candidateSources().get("kubernetes"))
                    .contains("gliner_span");
        }
    }

    @Test
    void nerSidecarDegradedFallsBackToPrimaryExtraction(CapturedOutput output) throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(postgres.getId(), postgres),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            when(dictionary.patternToEntityId()).thenReturn(Map.of("postgresql", "postgres"));

            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcFixture.grpcClients(),
                            requestContextFactory(),
                            properties("custom", true),
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            nerSidecarProperties(true),
                            defaultBridgeSurfaceProperties(),
                            topicFitService(grpcFixture.grpcClients(), true),
                            new ObjectMapper(),
                            Map.<String, EntityExtractionStrategy>of(
                                    "custom", titleStrategy("postgres", 0.8d)),
                            dictionary,
                            (text, labels) -> {
                                throw new IllegalStateException("timeout");
                            },
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL guide")));

            assertThat(response.pageEntities())
                    .extracting(BrowserAnnotationResponse.AnnotationEntity::id)
                    .containsExactly("postgres");
            assertThat(output.getOut()).contains("degraded=ner_sidecar");
        }
    }

    @Test
    void annotatePage_debugIncludesCandidateSourcesSummary() throws Exception {
        Entity kubernetes = entity("kubernetes", "Kubernetes", "Container orchestration");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(kubernetes.getId(), kubernetes),
                        request -> SearchEntitiesResponse.getDefaultInstance(),
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();

            Client client = mock(Client.class);
            Index index = mock(Index.class);
            Searchable searchable = mock(Searchable.class);
            when(client.index("technologies")).thenReturn(index);
            when(index.search(any(SearchRequest.class))).thenReturn(searchable);
            java.util.HashMap<String, Object> hit = new java.util.HashMap<>();
            hit.put("id", "kubernetes");
            hit.put("_rankingScore", 1.0d);
            when(searchable.getHits()).thenReturn(new ArrayList<>(List.of(hit)));

            AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
            Trie emptyTrie = Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps().build();
            when(dictionary.bodyTrie()).thenReturn(emptyTrie);
            when(dictionary.titleHeadingTrie()).thenReturn(emptyTrie);
            when(dictionary.patternToEntityId()).thenReturn(Map.of());

            BrowserFacadeProperties properties = propertiesWithDebug("meili_ac", true);
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "meili_ac",
                                    new MeiliAcExtractionStrategy(properties, dictionary, client)),
                            ObservationRegistry.NOOP);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("Kubernetes guide")));

            assertThat(response.debug()).isNotNull();
            assertThat(response.debug().candidateProvenance()).containsKey("kubernetes");
            assertThat(response.debug().candidateSources()).containsKey("kubernetes");
            assertThat(response.debug().candidateSources().get("kubernetes"))
                    .contains("meili_title");
        }
    }

    @Test
    void annotatePage_emitsObservationTree_withSafeLowCardinalityAttributes() throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(postgres.getId(), postgres),
                        request -> {
                            SearchEntitiesResponse.Builder response =
                                    SearchEntitiesResponse.newBuilder();
                            if (request.getQuery().toLowerCase().contains("postgres")) {
                                response.addResults(searchHit(postgres, 1.0f, 0.8f));
                            }
                            return response.setTotalCount(response.getResultsCount()).build();
                        },
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeProperties properties = properties("token_frequency", false);
            io.micrometer.observation.tck.TestObservationRegistry registry =
                    io.micrometer.observation.tck.TestObservationRegistry.create();
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "token_frequency",
                                    new TokenFrequencyExtractionStrategy(grpcClients, properties)),
                            registry);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL guide")));

            assertThat(response.rankers()).isNull();

            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.annotate")
                    .that()
                    .hasLowCardinalityKeyValue("tp.surface", "browser_sidepanel")
                    .hasLowCardinalityKeyValue("tp.head_status", "complete")
                    .hasBeenStopped();
            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.annotate.infer_entities");
            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.annotate.fetch_related");
            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo(
                            "techpulse.browser.annotate.fetch_recommendations");
            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.annotate.assemble_response");
        }
    }

    @Test
    void annotatePage_shadowRankingFlagAddsTelemetryAndRankingObservations() throws Exception {
        Entity postgres = entity("postgres", "PostgreSQL", "Relational database");
        try (GrpcFixture grpcFixture =
                grpcFixture(
                        Map.of(postgres.getId(), postgres),
                        request -> {
                            SearchEntitiesResponse.Builder response =
                                    SearchEntitiesResponse.newBuilder();
                            if (request.getQuery().toLowerCase().contains("postgres")) {
                                response.addResults(searchHit(postgres, 1.0f, 0.8f));
                            }
                            return response.setTotalCount(response.getResultsCount()).build();
                        },
                        request -> ResolveAliasResponse.newBuilder().setFound(false).build())) {
            InternalGrpcClients grpcClients = grpcFixture.grpcClients();
            BrowserFacadeProperties properties =
                    propertiesWithRankingShadow("token_frequency", false);
            io.micrometer.observation.tck.TestObservationRegistry registry =
                    io.micrometer.observation.tck.TestObservationRegistry.create();
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "token_frequency",
                                    new TokenFrequencyExtractionStrategy(grpcClients, properties)),
                            registry);

            BrowserAnnotationResponse response =
                    service.annotatePage(request(titleSnapshot("PostgreSQL guide")));

            assertThat(response.rankers()).isNotNull();
            assertThat(response.rankers().active()).isEqualTo("deterministic_v1");
            assertThat(response.rankers().shadow()).isEqualTo("ml_ltr_v0");
            assertThat(response.rankers().activeScores())
                    .extracting(BrowserAnnotationResponse.RankingScore::id)
                    .containsExactly("postgres");
            assertThat(response.rankers().shadowScores())
                    .extracting(BrowserAnnotationResponse.RankingScore::id)
                    .containsExactly("postgres");
            assertThat(response.rankers().rankDiff())
                    .extracting(BrowserAnnotationResponse.RankingDiff::delta)
                    .containsExactly(0);
            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.ranking.active")
                    .that()
                    .hasLowCardinalityKeyValue("tp.ranker", "deterministic_v1")
                    .hasBeenStopped();
            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.ranking.shadow")
                    .that()
                    .hasLowCardinalityKeyValue("tp.ranker", "ml_ltr_v0")
                    .hasBeenStopped();
        }
    }

    @Test
    void ingestEvents_emitsObservation_withBatchAndAcceptedCounts() throws Exception {
        // The gRPC BlockingStub is final, so route through a real in-process
        // server instead of trying to mock the stub.
        String serverName = InProcessServerBuilder.generateName();
        Server server =
                InProcessServerBuilder.forName(serverName)
                        .directExecutor()
                        .addService(
                                new com.techpulse.proto.streaming.StreamingSignalServiceGrpc
                                        .StreamingSignalServiceImplBase() {
                                    @Override
                                    public void recordUserEvent(
                                            com.techpulse.proto.streaming.RecordUserEventRequest
                                                    req,
                                            StreamObserver<
                                                            com.techpulse.proto.streaming
                                                                    .RecordUserEventResponse>
                                                    obs) {
                                        obs.onNext(
                                                com.techpulse.proto.streaming
                                                        .RecordUserEventResponse.newBuilder()
                                                        .setEventId("evt-1")
                                                        .setStatus("accepted")
                                                        .build());
                                        obs.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        ManagedChannel channel =
                InProcessChannelBuilder.forName(serverName).directExecutor().build();
        try {
            InternalGrpcClients grpcClients = mock(InternalGrpcClients.class);
            when(grpcClients.getStreamingSignalServiceStub())
                    .thenReturn(
                            com.techpulse.proto.streaming.StreamingSignalServiceGrpc
                                    .newBlockingStub(channel));

            io.micrometer.observation.tck.TestObservationRegistry registry =
                    io.micrometer.observation.tck.TestObservationRegistry.create();
            BrowserFacadeProperties properties = properties("token_frequency", false);
            BrowserFacadeService service =
                    new BrowserFacadeService(
                            grpcClients,
                            requestContextFactory(),
                            properties,
                            corroborationProperties(),
                            topicFitProperties(true),
                            denseRetrievalProperties(false),
                            topicFitService(grpcClients, true),
                            new ObjectMapper(),
                            Map.of(
                                    "token_frequency",
                                    new TokenFrequencyExtractionStrategy(grpcClients, properties)),
                            registry);

            com.techpulse.gateway.rest.dto.BrowserEventsBatchRequest batch =
                    new com.techpulse.gateway.rest.dto.BrowserEventsBatchRequest(
                            List.of(
                                    new com.techpulse.gateway.rest.dto.BrowserEventsBatchRequest
                                            .BrowserEventEnvelope(
                                            "evt-1",
                                            "card_impression",
                                            "2026-04-22T00:00:00Z",
                                            "visitor-1",
                                            "session-1",
                                            "tab-s-1",
                                            1,
                                            "https://example.com",
                                            Map.of("cardId", "search:postgres"),
                                            "req-1")));

            service.ingestEvents(batch);

            io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                    .hasObservationWithNameEqualTo("techpulse.browser.events.ingest")
                    .that()
                    .hasLowCardinalityKeyValue("tp.surface", "browser_sidepanel")
                    .hasLowCardinalityKeyValue("tp.batch_size", "1")
                    .hasLowCardinalityKeyValue("tp.accepted_count", "1")
                    .hasLowCardinalityKeyValue("tp.rejected_count", "0")
                    .hasBeenStopped();
        } finally {
            channel.shutdownNow();
            server.shutdownNow();
        }
    }

    private static RequestContextFactory requestContextFactory() {
        RequestContextFactory factory = mock(RequestContextFactory.class);
        when(factory.create())
                .thenReturn(RequestContext.newBuilder().setRequestId("req-1").build());
        return factory;
    }

    private static CorroborationProperties corroborationProperties() {
        return new CorroborationProperties(
                1.0d,
                0.2d,
                0.25d,
                1,
                Set.of(
                        "meili_title",
                        "ac_title",
                        "meili_heading",
                        "ac_heading",
                        "meili_selection",
                        "ac_selection"),
                Set.of("meili_body", "ac_body", "token_frequency_alias", "gliner_span"),
                true);
    }

    private static TopicFitProperties topicFitProperties(boolean enabled) {
        return new TopicFitProperties(enabled, 0.5d, 0.35d, 150, 4000, 0.7d);
    }

    private static DenseRetrievalProperties denseRetrievalProperties(boolean active) {
        return new DenseRetrievalProperties(active, 0.35d, 25, 250, 4000);
    }

    private static NerSidecarProperties nerSidecarProperties(boolean active) {
        return new NerSidecarProperties(
                active,
                "http://ner-sidecar:8080",
                500,
                4000,
                0.3d,
                List.of(
                        "software tool",
                        "cloud platform",
                        "container technology",
                        "programming language",
                        "database",
                        "infrastructure tool"));
    }

    private static TopicFitService topicFitService(InternalGrpcClients grpcClients, boolean enabled) {
        return new TopicFitService(grpcClients, topicFitProperties(enabled));
    }

    private static BridgeSurfaceProperties defaultBridgeSurfaceProperties() {
        return new BridgeSurfaceProperties(
                true,
                0.0f,
                0.8f,
                java.util.Set.of("common_word", "generated"),
                java.util.Set.of("never_surface", "debug_only", "title_heading_only"));
    }

    private static BrowserFacadeProperties properties(String strategy) {
        return properties(strategy, true, false);
    }

    private static BrowserFacadeProperties propertiesWithDebug(String strategy, boolean debug) {
        return properties(strategy, true, debug);
    }

    private static BrowserFacadeProperties propertiesWithRankingShadow(
            String strategy, boolean debug) {
        return properties(strategy, true, debug, true);
    }

    private static BrowserFacadeProperties properties(String strategy, boolean debug) {
        return properties(strategy, true, debug);
    }

    private static BrowserFacadeProperties properties(
            String strategy, boolean aliasGovernanceEnabled, boolean debug) {
        return properties(strategy, aliasGovernanceEnabled, debug, false);
    }

    private static BrowserFacadeProperties properties(
            String strategy,
            boolean aliasGovernanceEnabled,
            boolean debug,
            boolean rankingShadowEnabled) {
        return new BrowserFacadeProperties(
                40_000,
                5_000,
                50,
                100,
                100,
                6,
                8,
                6,
                4,
                5,
                60,
                4_000,
                strategy,
                "http://meilisearch:7700",
                "",
                "technologies",
                500,
                10,
                3600,
                3,
                aliasGovernanceEnabled,
                debug,
                "",
                "",
                false,
                1.5d,
                rankingShadowEnabled);
    }

    private static BrowserAnnotateRequest request(BrowserAnnotateRequest.PageSnapshot snapshot) {
        return new BrowserAnnotateRequest(snapshot, "visitor-1", "session-1", "tab-session-1");
    }

    private static BrowserAnnotateRequest.PageSnapshot titleSnapshot(String title) {
        return new BrowserAnnotateRequest.PageSnapshot(
                "https://example.com/postgres",
                "https://example.com/postgres",
                "example.com",
                title,
                title,
                List.of(new BrowserAnnotateRequest.PageHeading(1, title)),
                List.of(),
                title,
                "hash-1",
                null);
    }

    private static BatchEntityResponse batchEntities(
            BatchGetEntitiesRequest request, Map<String, Entity> entitiesById) {
        BatchEntityResponse.Builder response = BatchEntityResponse.newBuilder();
        for (String id : request.getIdsList()) {
            Entity entity = entitiesById.get(id);
            if (entity != null) {
                response.addEntities(entity);
            }
        }
        return response.build();
    }

    private static Entity entity(String id, String canonicalName, String description) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(canonicalName)
                .setDescription(description)
                .setQualityScore(0.9f)
                .build();
    }

    private static EntityEmbedding entityEmbedding(String id, float... values) {
        EntityEmbedding.Builder builder =
                EntityEmbedding.newBuilder().setId(id).setModelVersion("all-MiniLM-L6-v2");
        for (float value : values) {
            builder.addEmbedding(value);
        }
        return builder.build();
    }

    private static EntityExtractionStrategy titleStrategy(String entityId, double score) {
        return (snapshot, context) ->
                List.of(
                        new EntityExtractionStrategy.ExtractionCandidate(
                                entityId,
                                score,
                                List.of(
                                        EntityExtractionStrategy.SignalSource.withMentions(
                                                "meili_title", score, 1, 1))));
    }

    private static List<Float> unitEmbedding() {
        return List.of(1.0f, 0.0f, 0.0f);
    }

    private static SearchHit searchHit(Entity entity, float lexicalScore, float semanticScore) {
        return SearchHit.newBuilder()
                .setEntity(entity)
                .setLexicalScore(lexicalScore)
                .setSemanticScore(semanticScore)
                .build();
    }

    private static GrpcFixture grpcFixture(
            Map<String, Entity> entitiesById,
            Function<SearchEntitiesRequest, SearchEntitiesResponse> searchHandler,
            Function<ResolveAliasRequest, ResolveAliasResponse> resolveAliasHandler)
            throws Exception {
        return grpcFixture(
                entitiesById,
                searchHandler,
                resolveAliasHandler,
                request -> GetRelatedTechnologiesResponse.getDefaultInstance(),
                request -> BatchGetEmbeddingsResponse.getDefaultInstance(),
                request -> EmbedTextResponse.getDefaultInstance(),
                request -> FindEntitiesByTextResponse.getDefaultInstance());
    }

    private static GrpcFixture grpcFixture(
            Map<String, Entity> entitiesById,
            Function<SearchEntitiesRequest, SearchEntitiesResponse> searchHandler,
            Function<ResolveAliasRequest, ResolveAliasResponse> resolveAliasHandler,
            Function<GetRelatedTechnologiesRequest, GetRelatedTechnologiesResponse> graphHandler)
            throws Exception {
        return grpcFixture(
                entitiesById,
                searchHandler,
                resolveAliasHandler,
                graphHandler,
                request -> BatchGetEmbeddingsResponse.getDefaultInstance(),
                request -> EmbedTextResponse.getDefaultInstance(),
                request -> FindEntitiesByTextResponse.getDefaultInstance());
    }

    private static GrpcFixture grpcFixture(
            Map<String, Entity> entitiesById,
            Function<SearchEntitiesRequest, SearchEntitiesResponse> searchHandler,
            Function<ResolveAliasRequest, ResolveAliasResponse> resolveAliasHandler,
            Function<GetRelatedTechnologiesRequest, GetRelatedTechnologiesResponse> graphHandler,
            Function<BatchGetEmbeddingsRequest, BatchGetEmbeddingsResponse> embeddingsHandler,
            Function<EmbedTextRequest, EmbedTextResponse> embedTextHandler,
            Function<FindEntitiesByTextRequest, FindEntitiesByTextResponse>
                    findEntitiesByTextHandler)
            throws Exception {
        return new GrpcFixture(
                entitiesById,
                searchHandler,
                resolveAliasHandler,
                graphHandler,
                embeddingsHandler,
                embedTextHandler,
                findEntitiesByTextHandler);
    }

    private static Adjacency adjacency(String targetId, String relationType, float weight) {
        return Adjacency.newBuilder()
                .setToEntityId(targetId)
                .setRelationRef(RelationRef.newBuilder().setKey(relationType).build())
                .setWeight(weight)
                .build();
    }

    private static final class GrpcFixture implements AutoCloseable {
        private final ManagedChannel channel;
        private final Server server;
        private final InternalGrpcClients grpcClients;

        private GrpcFixture(
                Map<String, Entity> entitiesById,
                Function<SearchEntitiesRequest, SearchEntitiesResponse> searchHandler,
                Function<ResolveAliasRequest, ResolveAliasResponse> resolveAliasHandler,
                Function<GetRelatedTechnologiesRequest, GetRelatedTechnologiesResponse>
                        graphHandler,
                Function<BatchGetEmbeddingsRequest, BatchGetEmbeddingsResponse> embeddingsHandler,
                Function<EmbedTextRequest, EmbedTextResponse> embedTextHandler,
                Function<FindEntitiesByTextRequest, FindEntitiesByTextResponse>
                        findEntitiesByTextHandler)
                throws Exception {
            String serverName = InProcessServerBuilder.generateName();
            server =
                    InProcessServerBuilder.forName(serverName)
                            .directExecutor()
                            .addService(
                                    new CatalogServiceGrpc.CatalogServiceImplBase() {
                                        @Override
                                        public void searchEntities(
                                                SearchEntitiesRequest request,
                                                StreamObserver<SearchEntitiesResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(searchHandler.apply(request));
                                            responseObserver.onCompleted();
                                        }

                                        @Override
                                        public void resolveAlias(
                                                ResolveAliasRequest request,
                                                StreamObserver<ResolveAliasResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    resolveAliasHandler.apply(request));
                                            responseObserver.onCompleted();
                                        }

                                        @Override
                                        public void batchGetEntities(
                                                BatchGetEntitiesRequest request,
                                                StreamObserver<BatchEntityResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    batchEntities(request, entitiesById));
                                            responseObserver.onCompleted();
                                        }

                                        @Override
                                        public void batchGetEmbeddings(
                                                BatchGetEmbeddingsRequest request,
                                                StreamObserver<BatchGetEmbeddingsResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    embeddingsHandler.apply(request));
                                            responseObserver.onCompleted();
                                        }

                                        @Override
                                        public void embedText(
                                                EmbedTextRequest request,
                                                StreamObserver<EmbedTextResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    embedTextHandler.apply(request));
                                            responseObserver.onCompleted();
                                        }

                                        @Override
                                        public void findEntitiesByText(
                                                FindEntitiesByTextRequest request,
                                                StreamObserver<FindEntitiesByTextResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    findEntitiesByTextHandler.apply(request));
                                            responseObserver.onCompleted();
                                        }
                                    })
                            .addService(
                                    new GraphServiceGrpc.GraphServiceImplBase() {
                                        @Override
                                        public void getRelatedTechnologies(
                                                GetRelatedTechnologiesRequest request,
                                                StreamObserver<GetRelatedTechnologiesResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(graphHandler.apply(request));
                                            responseObserver.onCompleted();
                                        }
                                    })
                            .addService(
                                    new RecommendationServiceGrpc.RecommendationServiceImplBase() {
                                        @Override
                                        public void discoverTechnologies(
                                                com.techpulse.proto.recommendation
                                                                .DiscoverTechnologiesRequest
                                                        request,
                                                StreamObserver<DiscoverTechnologiesResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    DiscoverTechnologiesResponse
                                                            .getDefaultInstance());
                                            responseObserver.onCompleted();
                                        }
                                    })
                            .build()
                            .start();

            channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
            grpcClients = mock(InternalGrpcClients.class);
            when(grpcClients.getCatalogServiceStub())
                    .thenReturn(CatalogServiceGrpc.newBlockingStub(channel));
            when(grpcClients.getGraphServiceStub())
                    .thenReturn(GraphServiceGrpc.newBlockingStub(channel));
            when(grpcClients.getRecommendationServiceStub())
                    .thenReturn(RecommendationServiceGrpc.newBlockingStub(channel));
        }

        private InternalGrpcClients grpcClients() {
            return grpcClients;
        }

        @Override
        public void close() {
            channel.shutdownNow();
            server.shutdownNow();
        }
    }
}
