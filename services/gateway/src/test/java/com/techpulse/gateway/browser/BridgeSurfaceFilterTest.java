package com.techpulse.gateway.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.browser.BrowserFacadeProperties.BridgeSurfaceProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.CorroborationProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.DenseRetrievalProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserAnnotationResponse;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BridgeSurfaceFilterTest {

    @Test
    void filterDisabledAllowsAnyEntity() {
        BrowserFacadeService service = service(new BridgeSurfaceProperties(
                false, 0.0f, 0.8f, Set.of("common_word"), Set.of("title_heading_only")));
        Entity junk = Entity.newBuilder().setId("with").setCanonicalName("With").build();
        AliasEnrichment enrichedAsCommonWord = AliasEnrichment.newBuilder()
                .setEntityId("with")
                .setAliasText("with")
                .setMatchPolicy("body_allowed")
                .setAliasKind("common_word")
                .setSurfaceable(true)
                .setAmbiguityScore(0.0f)
                .build();

        assertThat(service.isBridgeSurfaceable(junk, List.of(enrichedAsCommonWord))).isTrue();
    }

    @Test
    void missingEnrichmentDefaultsToPassThrough() {
        BrowserFacadeService service = service(defaultProps());
        Entity pnpm = Entity.newBuilder()
                .setId("pnpm")
                .setCanonicalName("Pnpm")
                .setQualityScore(0.6f)
                .build();

        assertThat(service.isBridgeSurfaceable(pnpm, List.of())).isTrue();
    }

    @Test
    void commonWordAliasKindIsDropped() {
        BrowserFacadeService service = service(defaultProps());
        Entity junk = Entity.newBuilder()
                .setId("with")
                .setCanonicalName("With")
                .setQualityScore(1.0f)
                .build();
        AliasEnrichment onlyCommonWord = AliasEnrichment.newBuilder()
                .setEntityId("with")
                .setAliasText("with")
                .setMatchPolicy("body_allowed")
                .setAliasKind("common_word")
                .setSurfaceable(true)
                .setAmbiguityScore(0.1f)
                .build();

        assertThat(service.isBridgeSurfaceable(junk, List.of(onlyCommonWord))).isFalse();
    }

    @Test
    void titleHeadingOnlyPolicyIsDroppedWhenItIsTheOnlyAlias() {
        BrowserFacadeService service = service(defaultProps());
        Entity ambiguous = Entity.newBuilder()
                .setId("cmd")
                .setCanonicalName("cmd")
                .setQualityScore(0.5f)
                .build();
        AliasEnrichment titleOnly = AliasEnrichment.newBuilder()
                .setEntityId("cmd")
                .setAliasText("cmd")
                .setMatchPolicy("title_heading_only")
                .setAliasKind("acronym")
                .setSurfaceable(true)
                .setAmbiguityScore(0.5f)
                .build();

        assertThat(service.isBridgeSurfaceable(ambiguous, List.of(titleOnly))).isFalse();
    }

    @Test
    void principledAliasKeepsEntityEvenAlongsideNoisyOnes() {
        BrowserFacadeService service = service(defaultProps());
        Entity react = Entity.newBuilder()
                .setId("react")
                .setCanonicalName("React")
                .setQualityScore(0.9f)
                .build();
        AliasEnrichment package_ = AliasEnrichment.newBuilder()
                .setEntityId("react")
                .setAliasText("react")
                .setMatchPolicy("body_allowed")
                .setAliasKind("package")
                .setSurfaceable(true)
                .setAmbiguityScore(0.0f)
                .build();
        AliasEnrichment noisy = AliasEnrichment.newBuilder()
                .setEntityId("react")
                .setAliasText("re")
                .setMatchPolicy("title_heading_only")
                .setAliasKind("acronym")
                .setSurfaceable(false)
                .setAmbiguityScore(0.9f)
                .build();

        assertThat(service.isBridgeSurfaceable(react, List.of(package_, noisy))).isTrue();
    }

    @Test
    void entityWithoutAnyPositiveSignal_isDropped() {
        // An entity whose ONLY alias is a non-excluded canonical (e.g.,
        // "Make" the build tool without registry/repo/acronym proof, with
        // entity_type='unknown' and default tech_relevance_score=0.0) has
        // no positive tech signal, so it should not be surfaced as a
        // bridge even though its alias survives stage-1. This is the
        // live regression that leaked "Make" / "Long" / "COM" onto the
        // Tailscale bridges even after the wordfreq common-word tag.
        BrowserFacadeService service = service(defaultProps());
        Entity noSignal = Entity.newBuilder()
                .setId("make")
                .setCanonicalName("Make")
                .setEntityType("unknown")
                .setTechRelevanceScore(0.0f)
                .setQualityScore(0.5f)
                .build();
        AliasEnrichment onlyCanonicalNonCommon = AliasEnrichment.newBuilder()
                .setEntityId("make")
                .setAliasText("make")
                .setMatchPolicy("body_allowed")
                .setAliasKind("canonical")
                .setSurfaceable(true)
                .setAmbiguityScore(0.1f)
                .build();
        assertThat(service.isBridgeSurfaceable(noSignal, List.of(onlyCanonicalNonCommon)))
                .isFalse();
    }

    @Test
    void entityWithHighTechRelevance_survivesPositiveGate() {
        BrowserFacadeService service = service(defaultProps());
        Entity curated = Entity.newBuilder()
                .setId("databricks")
                .setCanonicalName("Databricks")
                .setEntityType("company")
                .setTechRelevanceScore(0.85f)
                .build();
        AliasEnrichment canonical = AliasEnrichment.newBuilder()
                .setEntityId("databricks")
                .setAliasText("databricks")
                .setMatchPolicy("body_allowed")
                .setAliasKind("canonical")
                .setSurfaceable(true)
                .setAmbiguityScore(0.0f)
                .build();
        assertThat(service.isBridgeSurfaceable(curated, List.of(canonical))).isTrue();
    }

    @Test
    void lowQualityEntityWithOnlyAcronymAlias_isDropped() {
        // Regression: "Biochemical Algorithms Library" (BALL) — a niche
        // wikidata row with entity_type=library (in the positive set),
        // acronym alias "BALL" (no registry proof), default
        // tech_relevance_score=0.65, and quality_score=0.4. Previously
        // leaked onto bridges because positive entity_type OR-ed with
        // acronym alias bypassed the tech-relevance floor. The quality
        // gate on the soft signal now drops it.
        BrowserFacadeService service = service(defaultProps());
        Entity ball = Entity.newBuilder()
                .setId("ball")
                .setCanonicalName("Biochemical Algorithms Library")
                .setEntityType("library")
                .setTechRelevanceScore(0.65f)
                .setQualityScore(0.4f)
                .build();
        AliasEnrichment acronym = AliasEnrichment.newBuilder()
                .setEntityId("ball")
                .setAliasText("BALL")
                .setMatchPolicy("body_allowed")
                .setAliasKind("acronym")
                .setSurfaceable(true)
                .setAmbiguityScore(0.3f)
                .build();
        assertThat(service.isBridgeSurfaceable(ball, List.of(acronym))).isFalse();
    }

    @Test
    void entityWithPackageAliasKind_survivesPositiveGate() {
        // No entity_type, no tech_relevance_score — a package alias alone
        // is a strong-enough positive signal.
        BrowserFacadeService service = service(defaultProps());
        Entity entity = Entity.newBuilder()
                .setId("react")
                .setCanonicalName("React")
                .build();
        AliasEnrichment pkg = AliasEnrichment.newBuilder()
                .setEntityId("react")
                .setAliasText("react")
                .setMatchPolicy("body_allowed")
                .setAliasKind("package")
                .setSurfaceable(true)
                .setAmbiguityScore(0.0f)
                .build();
        assertThat(service.isBridgeSurfaceable(entity, List.of(pkg))).isTrue();
    }

    @Test
    void highAmbiguityIsDroppedEvenWhenBodyAllowed() {
        BrowserFacadeService service = service(defaultProps());
        Entity ambiguous = Entity.newBuilder()
                .setId("make")
                .setCanonicalName("Make")
                .setQualityScore(0.7f)
                .build();
        AliasEnrichment highAmbiguity = AliasEnrichment.newBuilder()
                .setEntityId("make")
                .setAliasText("make")
                .setMatchPolicy("body_allowed")
                .setAliasKind("canonical")
                .setSurfaceable(true)
                .setAmbiguityScore(0.95f)
                .build();

        assertThat(service.isBridgeSurfaceable(ambiguous, List.of(highAmbiguity))).isFalse();
    }

    @Test
    void qualityScoreFloorDropsLowQualityWhenNoEnrichment() {
        BrowserFacadeService service = service(new BridgeSurfaceProperties(
                true,
                0.2f,
                0.8f,
                Set.of("common_word", "generated"),
                Set.of("never_surface", "debug_only", "title_heading_only")));
        Entity tinyJunk = Entity.newBuilder()
                .setId("long")
                .setCanonicalName("Long")
                .setQualityScore(0.05f)
                .build();

        assertThat(service.isBridgeSurfaceable(tinyJunk, List.of())).isFalse();
    }

    @Test
    void toRecommendationsDropsCommonWordEntityAlongsideBridgeFilter() {
        // The Recommendation card path is a separate response field from
        // bridgeSuggestions but shares the same upstream recommendation
        // service. This test verifies both fields converge on the same
        // governance decision — junk tagged common_word must not leak to
        // either surface even when the other passes.
        BrowserFacadeService service = service(defaultProps());

        Entity make = Entity.newBuilder()
                .setId("make")
                .setCanonicalName("Make")
                .setQualityScore(0.6f)
                .build();
        Entity react = Entity.newBuilder()
                .setId("react")
                .setCanonicalName("React")
                .setQualityScore(0.9f)
                .build();

        DiscoverTechnologiesResponse upstream = DiscoverTechnologiesResponse.newBuilder()
                .addRecommendations(
                        Recommendation.newBuilder().setEntityId("make").setScore(0.9f).build())
                .addRecommendations(
                        Recommendation.newBuilder().setEntityId("react").setScore(0.8f).build())
                .build();

        AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
        when(dictionary.aliasEnrichmentByEntityId())
                .thenReturn(Map.of(
                        "make",
                        List.of(AliasEnrichment.newBuilder()
                                .setEntityId("make")
                                .setAliasText("make")
                                .setMatchPolicy("body_allowed")
                                .setAliasKind("common_word")
                                .setSurfaceable(true)
                                .setAmbiguityScore(0.0f)
                                .build()),
                        "react",
                        List.of(AliasEnrichment.newBuilder()
                                .setEntityId("react")
                                .setAliasText("react")
                                .setMatchPolicy("body_allowed")
                                .setAliasKind("package")
                                .setSurfaceable(true)
                                .setAmbiguityScore(0.0f)
                                .build())));
        BrowserFacadeService filteringService = serviceWithDictionary(defaultProps(), dictionary);

        BrowserFacadeService.RecommendationResult result =
                new BrowserFacadeService.RecommendationResult(
                        upstream, Map.of("make", make, "react", react), false);

        List<BrowserAnnotationResponse.Recommendation> recommendations =
                filteringService.toRecommendations(result);

        assertThat(recommendations)
                .extracting(BrowserAnnotationResponse.Recommendation::entityId)
                .containsExactly("react")
                .doesNotContain("make");
    }

    private static BrowserFacadeService serviceWithDictionary(
            BridgeSurfaceProperties bridgeProps, AliasDictionaryService dictionary) {
        RequestContextFactory factory = mock(RequestContextFactory.class);
        when(factory.create()).thenReturn(RequestContext.getDefaultInstance());
        return new BrowserFacadeService(
                mock(InternalGrpcClients.class),
                factory,
                minimalProperties(),
                corroboration(),
                topicFit(),
                denseRetrieval(),
                ner(),
                bridgeProps,
                mock(TopicFitService.class),
                new ObjectMapper(),
                Map.<String, EntityExtractionStrategy>of(),
                dictionary,
                (text, labels) -> new NerSidecarClient.SpanResponse(List.of(), false),
                ObservationRegistry.NOOP);
    }

    @Test
    void qualityScoreFloorDoesNotDropHighQualityEntityWithoutEnrichment() {
        BrowserFacadeService service = service(new BridgeSurfaceProperties(
                true,
                0.2f,
                0.8f,
                Set.of("common_word", "generated"),
                Set.of("never_surface", "debug_only", "title_heading_only")));
        Entity solidEntity = Entity.newBuilder()
                .setId("istio")
                .setCanonicalName("Istio")
                .setQualityScore(0.6f)
                .build();

        assertThat(service.isBridgeSurfaceable(solidEntity, List.of())).isTrue();
    }

    private static BridgeSurfaceProperties defaultProps() {
        return new BridgeSurfaceProperties(
                true,
                0.0f,
                0.8f,
                Set.of("common_word", "generated"),
                Set.of("never_surface", "debug_only", "title_heading_only"));
    }

    private static BrowserFacadeService service(BridgeSurfaceProperties bridgeProps) {
        RequestContextFactory factory = mock(RequestContextFactory.class);
        when(factory.create()).thenReturn(RequestContext.getDefaultInstance());
        return new BrowserFacadeService(
                mock(InternalGrpcClients.class),
                factory,
                minimalProperties(),
                corroboration(),
                topicFit(),
                denseRetrieval(),
                ner(),
                bridgeProps,
                mock(TopicFitService.class),
                new ObjectMapper(),
                Map.<String, EntityExtractionStrategy>of(),
                mock(AliasDictionaryService.class),
                (text, labels) -> new NerSidecarClient.SpanResponse(List.of(), false),
                ObservationRegistry.NOOP);
    }

    private static BrowserFacadeProperties minimalProperties() {
        return new BrowserFacadeProperties(
                40_000, 5_000, 50, 100, 100, 6, 8, 6, 4, 5, 60, 4_000,
                "token_frequency",
                "http://meilisearch:7700",
                "",
                "technologies",
                500,
                10,
                3600,
                3,
                true,
                false,
                "",
                "",
                false,
                1.5d,
                false);
    }

    private static CorroborationProperties corroboration() {
        return new CorroborationProperties(
                1.0d, 0.2d, 0.25d, 1,
                Set.of("meili_title", "ac_title"),
                Set.of("meili_body", "ac_body"),
                true);
    }

    private static TopicFitProperties topicFit() {
        return new TopicFitProperties(false, 0.5d, 0.35d, 150, 4000, 0.7d);
    }

    private static DenseRetrievalProperties denseRetrieval() {
        return new DenseRetrievalProperties(false, 0.35d, 25, 250, 4000);
    }

    private static NerSidecarProperties ner() {
        return new NerSidecarProperties(
                false,
                "",
                500,
                4000,
                0.3d,
                List.of("software tool", "programming language"));
    }
}
