package com.techpulse.gateway.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.BridgeSurfaceProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.CorroborationProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.DenseRetrievalProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.LinkingProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.browser.BrowserFacadeService;
import com.techpulse.gateway.browser.TopicFitService;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.ExtractionCandidate;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.browser.linking.EntityLinkingService;
import com.techpulse.gateway.browser.linking.MentionClassifier;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.gateway.rest.dto.BrowserAnnotationResponse;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import io.micrometer.observation.tck.TestObservationRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BrowserQualityReplay {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String COMMAND =
            "JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :services:gateway:test --tests '*BrowserQualityReplay*'";
    private static final String SHADOW_DIFF_COMMAND =
            "JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :services:gateway:test --tests "
                    + "'*BrowserQualityReplay.replaysGatewayRankingShadowDiffWithinTolerance'";
    private static final double MAX_SHADOW_SCORE_DELTA = 0.002d;
    private static final int MAX_SHADOW_RANK_DELTA = 0;

    @Test
    void replaysGatewayLinkingFixtures() throws Exception {
        List<Fixture> fixtures = loadFixtures();
        assertThat(fixtures).as("gateway linking fixtures").isNotEmpty();

        List<Map<String, Object>> blockingRegressions = new ArrayList<>();
        List<Map<String, Object>> reportRegressions = new ArrayList<>();
        int expectedAnchorHits = 0;
        int expectedAnchorTotal = 0;
        int forbiddenAnchorHits = 0;

        for (Fixture fixture : fixtures) {
            ReplayCatalog catalog = catalogFor(fixture);
            try (GrpcFixture grpcFixture = new GrpcFixture(catalog.entitiesById())) {
                TestObservationRegistry registry = ObservationTestObservationRegistry.create();
                BrowserAnnotationResponse response =
                        service(grpcFixture.grpcClients(), catalog, registry)
                                .annotatePage(requestFor(fixture));
                ObservationTestObservationRegistry.assertBrowserAnnotateTree(registry);

                Set<String> actualAnchors = actualAnchors(response);
                int fixtureExpectedHits = exactHits(fixture.expectedAnchors(), actualAnchors);
                int fixtureForbiddenHits = forbiddenHits(fixture.forbiddenAnchors(), actualAnchors);
                expectedAnchorHits += fixtureExpectedHits;
                expectedAnchorTotal += fixture.expectedAnchors().size();
                forbiddenAnchorHits += fixtureForbiddenHits;

                double recall =
                        fixture.expectedAnchors().isEmpty()
                                ? 1.0d
                                : (double) fixtureExpectedHits / fixture.expectedAnchors().size();
                List<Map<String, Object>> fixtureRegressions = new ArrayList<>();
                if (recall < fixture.minExpectedAnchorRecall()) {
                    fixtureRegressions.add(
                            regression(
                                    fixture.id(),
                                    "high",
                                    "Expected anchor recall "
                                            + recall
                                            + " below minimum "
                                            + fixture.minExpectedAnchorRecall()
                                            + "; actual="
                                            + actualAnchors));
                }
                if (fixtureForbiddenHits > fixture.maxForbiddenAnchors()) {
                    fixtureRegressions.add(
                            regression(
                                    fixture.id(),
                                    "high",
                                    "Forbidden anchors "
                                            + fixtureForbiddenHits
                                            + " above maximum "
                                            + fixture.maxForbiddenAnchors()
                                            + "; actual="
                                            + actualAnchors));
                }
                if (fixture.knownRegression() == null) {
                    blockingRegressions.addAll(fixtureRegressions);
                    reportRegressions.addAll(fixtureRegressions);
                } else if (fixtureRegressions.isEmpty()) {
                    reportRegressions.add(knownRegressionCanBeRemoved(fixture));
                } else {
                    for (Map<String, Object> regression : fixtureRegressions) {
                        reportRegressions.add(knownRegressionWarning(fixture, regression));
                    }
                }
            }
        }

        Map<String, Object> metrics =
                new LinkedHashMap<>(
                        Map.of(
                                "fixtures", fixtures.size(),
                                "expectedAnchorHits", expectedAnchorHits,
                                "expectedAnchorTotal", expectedAnchorTotal,
                                "forbiddenAnchorHits", forbiddenAnchorHits,
                                "expectedAnchorRecall",
                                        expectedAnchorTotal == 0
                                                ? 1.0d
                                                : (double) expectedAnchorHits
                                                        / expectedAnchorTotal));
        QualityRunReport.write(
                "gateway_linking_replay",
                "gateway",
                1,
                COMMAND,
                metrics,
                suiteStatus(blockingRegressions, reportRegressions),
                reportRegressions,
                QualityRunReport.reportPath("gateway-linking.json"));

        assertThat(blockingRegressions).as("gateway linking replay regressions").isEmpty();
    }

    @Test
    void replaysGatewayRankingShadowDiffWithinTolerance() throws Exception {
        List<Fixture> fixtures = loadFixtures();
        assertThat(fixtures).as("gateway linking fixtures").isNotEmpty();

        List<Map<String, Object>> regressions = new ArrayList<>();
        double maxScoreDelta = 0.0d;
        int maxRankDelta = 0;

        for (Fixture fixture : fixtures) {
            ReplayCatalog catalog = catalogFor(fixture);
            try (GrpcFixture grpcFixture = new GrpcFixture(catalog.entitiesById())) {
                TestObservationRegistry registry = ObservationTestObservationRegistry.create();
                BrowserAnnotationResponse response =
                        service(grpcFixture.grpcClients(), catalog, registry, true)
                                .annotatePage(requestFor(fixture));
                ObservationTestObservationRegistry.assertBrowserAnnotateTree(registry);
                io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                        .hasObservationWithNameEqualTo("techpulse.browser.ranking.active");
                io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat(registry)
                        .hasObservationWithNameEqualTo("techpulse.browser.ranking.shadow");

                BrowserAnnotationResponse.RankingTelemetry rankers = response.rankers();
                if (rankers == null) {
                    regressions.add(
                            regression(fixture.id(), "high", "Expected rankers telemetry block"));
                    continue;
                }

                Map<String, BrowserAnnotationResponse.RankingScore> shadowById =
                        rankers.shadowScores().stream()
                                .collect(
                                        LinkedHashMap::new,
                                        (map, score) -> map.put(score.id(), score),
                                        Map::putAll);
                for (BrowserAnnotationResponse.RankingScore activeScore : rankers.activeScores()) {
                    BrowserAnnotationResponse.RankingScore shadowScore =
                            shadowById.get(activeScore.id());
                    if (shadowScore == null) {
                        regressions.add(
                                regression(
                                        fixture.id(),
                                        "high",
                                        "Missing shadow score for " + activeScore.id()));
                        continue;
                    }
                    double delta = Math.abs(shadowScore.score() - activeScore.score());
                    maxScoreDelta = Math.max(maxScoreDelta, delta);
                    if (delta > MAX_SHADOW_SCORE_DELTA) {
                        regressions.add(
                                regression(
                                        fixture.id(),
                                        "high",
                                        "Shadow score delta "
                                                + delta
                                                + " above tolerance "
                                                + MAX_SHADOW_SCORE_DELTA
                                                + " for "
                                                + activeScore.id()));
                    }
                }
                for (BrowserAnnotationResponse.RankingDiff diff : rankers.rankDiff()) {
                    int rankDelta = Math.abs(diff.delta());
                    maxRankDelta = Math.max(maxRankDelta, rankDelta);
                    if (rankDelta > MAX_SHADOW_RANK_DELTA) {
                        regressions.add(
                                regression(
                                        fixture.id(),
                                        "high",
                                        "Shadow rank delta "
                                                + rankDelta
                                                + " above tolerance "
                                                + MAX_SHADOW_RANK_DELTA
                                                + " for "
                                                + diff.id()));
                    }
                }
            }
        }

        Map<String, Object> metrics =
                new LinkedHashMap<>(
                        Map.of(
                                "fixtures", fixtures.size(),
                                "maxScoreDelta", maxScoreDelta,
                                "maxScoreDeltaTolerance", MAX_SHADOW_SCORE_DELTA,
                                "maxRankDelta", maxRankDelta,
                                "maxRankDeltaTolerance", MAX_SHADOW_RANK_DELTA));
        QualityRunReport.write(
                "gateway_ranking_shadow_diff",
                "gateway",
                1,
                SHADOW_DIFF_COMMAND,
                metrics,
                regressions,
                QualityRunReport.reportPath("gateway-ranking-shadow-diff.json"));

        assertThat(regressions).as("gateway ranking shadow diff regressions").isEmpty();
    }

    private static BrowserFacadeService service(
            InternalGrpcClients grpcClients, ReplayCatalog catalog, TestObservationRegistry registry) {
        return service(grpcClients, catalog, registry, false);
    }

    private static BrowserFacadeService service(
            InternalGrpcClients grpcClients,
            ReplayCatalog catalog,
            TestObservationRegistry registry,
            boolean rankingShadowEnabled) {
        TopicFitService topicFitService = mock(TopicFitService.class);
        when(topicFitService.fitScores(anyString(), anyCollection(), any(RequestContext.class)))
                .thenReturn(Map.of());
        LinkingProperties linking = linkingProperties();
        AliasDictionaryService aliasDictionary = aliasDictionary(catalog);
        return new BrowserFacadeService(
                grpcClients,
                requestContextFactory(),
                properties(rankingShadowEnabled),
                corroboration(),
                topicFit(),
                denseRetrieval(),
                ner(),
                bridgeSurface(),
                linking,
                topicFitService,
                JSON,
                Map.of("quality_fixture", extractionStrategy(catalog.entitiesById().keySet())),
                aliasDictionary,
                (text, labels) -> new NerSidecarClient.SpanResponse(List.of(), false),
                new EntityLinkingService(
                        aliasDictionary, new MentionClassifier(linking), linking),
                registry);
    }

    private static EntityExtractionStrategy extractionStrategy(Set<String> entityIds) {
        return (snapshot, context) ->
                entityIds.stream()
                        .map(
                                id ->
                                        new ExtractionCandidate(
                                                id,
                                                0.95d,
                                                List.of(SignalSource.of("meili_title", 0.95d))))
                        .toList();
    }

    private static BrowserAnnotateRequest requestFor(Fixture fixture) {
        String title = string(fixture.page(), "title", fixture.id());
        String body = string(fixture.page(), "bodySample", title);
        List<String> candidateMentions = stringList(fixture.page().get("candidateMentions"));
        String visibleText =
                title
                        + "\n\n"
                        + body
                        + (candidateMentions.isEmpty()
                                ? ""
                                : "\n\nCandidate mentions: "
                                        + String.join(", ", candidateMentions));
        BrowserAnnotateRequest.PageSnapshot snapshot =
                new BrowserAnnotateRequest.PageSnapshot(
                        fixture.url(),
                        fixture.url(),
                        domain(fixture.url()),
                        title,
                        visibleText,
                        List.of(new BrowserAnnotateRequest.PageHeading(1, title)),
                        List.of(),
                        "",
                        fixture.id(),
                        null);
        return new BrowserAnnotateRequest(snapshot, "quality", "gateway-linking", fixture.id());
    }

    private static ReplayCatalog catalogFor(Fixture fixture) {
        Map<String, Entity> entities = new LinkedHashMap<>();
        Map<String, List<String>> entityAliases = new LinkedHashMap<>();
        Map<String, List<AliasDictionaryService.EntityCandidate>> candidates =
                new LinkedHashMap<>();

        for (String label : fixture.expectedAnchors()) {
            String id = "expected-" + slug(label);
            entities.putIfAbsent(id, entity(id, label, "tool", 0.9f, 0.95f));
            addAlias(
                    candidates,
                    entityAliases,
                    id,
                    label,
                    "canonical",
                    "body_allowed",
                    "tool",
                    0.9f,
                    0.0f);
        }

        for (Map<String, Object> migrated : fixture.migratedBridgeFixtures()) {
            Map<String, Object> entityMap = map(migrated.get("entity"));
            String id = string(entityMap, "id", slug(string(migrated, "id", "entity")));
            String canonical = string(entityMap, "canonical_name", id);
            String entityType = string(entityMap, "entity_type", "unknown");
            float techRelevance = toFloat(entityMap.getOrDefault("tech_relevance_score", 0.65));
            float qualityScore = toFloat(entityMap.getOrDefault("quality_score", 0.9));
            entities.put(id, entity(id, canonical, entityType, techRelevance, qualityScore));
            for (Map<String, Object> alias : maps(migrated.get("aliases"))) {
                addAlias(
                        candidates,
                        entityAliases,
                        id,
                        string(alias, "text", canonical),
                        string(alias, "kind", "canonical"),
                        string(alias, "match_policy", "body_allowed"),
                        entityType,
                        techRelevance,
                        toFloat(alias.getOrDefault("ambiguity_score", 0.0)));
            }
        }

        return new ReplayCatalog(entities, patternToEntityIds(entityAliases), candidates);
    }

    private static AliasDictionaryService aliasDictionary(ReplayCatalog catalog) {
        AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
        when(dictionary.patternToEntityIds()).thenReturn(catalog.patternToEntityIds());
        when(dictionary.aliasCandidates(anyString()))
                .thenAnswer(
                        invocation ->
                                catalog.aliasCandidatesByPattern()
                                        .getOrDefault(normalize(invocation.getArgument(0)), List.of()));
        return dictionary;
    }

    private static Map<String, List<String>> patternToEntityIds(
            Map<String, List<String>> entityAliases) {
        Map<String, List<String>> patterns = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : entityAliases.entrySet()) {
            for (String alias : entry.getValue()) {
                patterns.computeIfAbsent(normalize(alias), ignored -> new ArrayList<>())
                        .add(entry.getKey());
            }
        }
        return patterns;
    }

    private static void addAlias(
            Map<String, List<AliasDictionaryService.EntityCandidate>> candidates,
            Map<String, List<String>> entityAliases,
            String entityId,
            String alias,
            String aliasKind,
            String matchPolicy,
            String entityType,
            float techRelevance,
            float ambiguity) {
        entityAliases.computeIfAbsent(entityId, ignored -> new ArrayList<>()).add(alias);
        candidates.computeIfAbsent(normalize(alias), ignored -> new ArrayList<>())
                .add(
                        new AliasDictionaryService.EntityCandidate(
                                entityId,
                                ambiguity,
                                aliasKind,
                                matchPolicy,
                                entityType,
                                techRelevance));
    }

    private static Set<String> actualAnchors(BrowserAnnotationResponse response) {
        Set<String> anchors = new LinkedHashSet<>();
        for (BrowserAnnotationResponse.AnnotationEntity entity : response.pageEntities()) {
            anchors.add(entity.label());
            anchors.add(entity.id());
        }
        return anchors;
    }

    private static int exactHits(List<String> expected, Set<String> actual) {
        int count = 0;
        for (String value : expected) {
            if (matchesExact(value, actual)) {
                count++;
            }
        }
        return count;
    }

    private static int forbiddenHits(List<String> forbidden, Set<String> actual) {
        int count = 0;
        for (String value : forbidden) {
            if (matchesForbidden(value, actual)) {
                count++;
            }
        }
        return count;
    }

    private static boolean matchesExact(String expected, Set<String> actual) {
        String normalizedExpected = normalize(expected);
        for (String value : actual) {
            if (normalizedExpected.equals(normalize(value))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesForbidden(String forbidden, Set<String> actual) {
        String normalizedForbidden = normalize(forbidden);
        for (String value : actual) {
            String normalizedActual = normalize(value);
            if (normalizedForbidden.equals(normalizedActual)
                    || normalizedForbidden.contains(normalizedActual)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> regression(
            String fixtureId, String severity, String message) {
        return Map.of(
                "suite", "gateway_linking_replay",
                "id", fixtureId,
                "severity", severity,
                "message", message);
    }

    private static String suiteStatus(
            List<Map<String, Object>> blockingRegressions,
            List<Map<String, Object>> reportRegressions) {
        if (!blockingRegressions.isEmpty()) {
            return "fail";
        }
        return reportRegressions.isEmpty() ? "pass" : "warn";
    }

    private static Map<String, Object> knownRegressionWarning(
            Fixture fixture, Map<String, Object> regression) {
        KnownRegression knownRegression = fixture.knownRegression();
        Map<String, Object> warning = new LinkedHashMap<>(regression);
        warning.put("severity", "info");
        warning.put("knownRegression", true);
        warning.put("bdIssue", knownRegression.bdIssue());
        warning.put(
                "message",
                "warn: knownRegression "
                        + knownRegression.bdIssue()
                        + " remains active; "
                        + regression.get("message")
                        + ". Note: "
                        + knownRegression.note());
        if (knownRegression.until() != null) {
            warning.put("until", knownRegression.until());
        }
        return warning;
    }

    private static Map<String, Object> knownRegressionCanBeRemoved(Fixture fixture) {
        KnownRegression knownRegression = fixture.knownRegression();
        Map<String, Object> warning = new LinkedHashMap<>();
        warning.put("suite", "gateway_linking_replay");
        warning.put("id", fixture.id());
        warning.put("severity", "info");
        warning.put("knownRegression", true);
        warning.put("bdIssue", knownRegression.bdIssue());
        warning.put(
                "message",
                "warn: knownRegression can be removed; fixture now meets the stricter expectation. "
                        + "Note: "
                        + knownRegression.note());
        if (knownRegression.until() != null) {
            warning.put("until", knownRegression.until());
        }
        return warning;
    }

    private static List<Fixture> loadFixtures() throws IOException {
        Path fixtureRoot =
                QualityRunReport.repoRoot()
                        .resolve("quality")
                        .resolve("fixtures")
                        .resolve("gateway-linking");
        List<Fixture> fixtures = new ArrayList<>();
        try (var paths = Files.walk(fixtureRoot)) {
            for (Path path :
                    paths.filter(Files::isRegularFile)
                            .filter(p -> p.toString().endsWith(".json"))
                            .sorted()
                            .toList()) {
                Map<String, Object> doc =
                        JSON.readValue(path.toFile(), new TypeReference<Map<String, Object>>() {});
                fixtures.add(Fixture.from(doc));
            }
        }
        return fixtures;
    }

    private static RequestContextFactory requestContextFactory() {
        RequestContextFactory factory = mock(RequestContextFactory.class);
        when(factory.create()).thenReturn(RequestContext.getDefaultInstance());
        return factory;
    }

    private static BrowserFacadeProperties properties(boolean rankingShadowEnabled) {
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
                "quality_fixture",
                "http://meilisearch:7700",
                "",
                "technologies",
                500,
                10,
                3600,
                3,
                true,
                true,
                "",
                "",
                false,
                1.5d,
                rankingShadowEnabled);
    }

    private static CorroborationProperties corroboration() {
        return new CorroborationProperties(
                1.0d,
                0.2d,
                0.25d,
                1,
                Set.of("meili_title", "ac_title"),
                Set.of("meili_body", "ac_body", "token_frequency_alias"),
                true);
    }

    private static TopicFitProperties topicFit() {
        return new TopicFitProperties(false, 0.5d, 0.35d, 150, 4000, 0.7d);
    }

    private static DenseRetrievalProperties denseRetrieval() {
        return new DenseRetrievalProperties(false, 0.35d, 25, 250, 4000);
    }

    private static NerSidecarProperties ner() {
        return new NerSidecarProperties(false, "", 500, 4000, 0.3d, List.of("software tool"));
    }

    private static BridgeSurfaceProperties bridgeSurface() {
        return new BridgeSurfaceProperties(
                true,
                0.0f,
                0.8f,
                Set.of("common_word", "generated"),
                Set.of("never_surface", "debug_only", "title_heading_only"));
    }

    private static LinkingProperties linkingProperties() {
        return new LinkingProperties(true, 0.55d, 0.45d, 0.50d, 0.65d, 5);
    }

    private static Entity entity(
            String id, String canonicalName, String entityType, float techRelevance, float quality) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(canonicalName)
                .setDescription(canonicalName)
                .setEntityType(entityType)
                .setTechRelevanceScore(techRelevance)
                .setQualityScore(quality)
                .build();
    }

    private static String domain(String url) {
        return url.replaceFirst("^https?://", "").replaceFirst("/.*$", "");
    }

    private static String slug(String value) {
        return normalize(value).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String string(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    private static float toFloat(Object value) {
        if (value instanceof Number number) {
            return number.floatValue();
        }
        return Float.parseFloat(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private record Fixture(
            String id,
            String url,
            Map<String, Object> page,
            List<Map<String, Object>> migratedBridgeFixtures,
            List<String> expectedAnchors,
            List<String> forbiddenAnchors,
            int maxForbiddenAnchors,
            double minExpectedAnchorRecall,
            KnownRegression knownRegression) {
        static Fixture from(Map<String, Object> doc) {
            Map<String, Object> input = map(doc.get("input"));
            Map<String, Object> expect = map(doc.get("expect"));
            Map<String, Object> migratedFixtures = map(input.get("migratedFixtures"));
            return new Fixture(
                    string(doc, "id", "unknown"),
                    string(doc, "url", "https://example.com"),
                    map(input.get("page")),
                    maps(migratedFixtures.get("bridgeFilter")),
                    stringList(expect.get("expectedAnchors")),
                    stringList(expect.get("forbiddenAnchors")),
                    ((Number) expect.getOrDefault("maxForbiddenAnchors", 0)).intValue(),
                    ((Number) expect.getOrDefault("minExpectedAnchorRecall", 1.0d)).doubleValue(),
                    KnownRegression.from(expect.get("knownRegression")));
        }
    }

    private record KnownRegression(String bdIssue, String note, String until) {
        static KnownRegression from(Object value) {
            Map<String, Object> knownRegression = map(value);
            if (knownRegression.isEmpty()) {
                return null;
            }
            return new KnownRegression(
                    string(knownRegression, "bdIssue", ""),
                    string(knownRegression, "note", ""),
                    string(knownRegression, "until", null));
        }
    }

    private record ReplayCatalog(
            Map<String, Entity> entitiesById,
            Map<String, List<String>> patternToEntityIds,
            Map<String, List<AliasDictionaryService.EntityCandidate>> aliasCandidatesByPattern) {}

    private static final class GrpcFixture implements AutoCloseable {
        private final ManagedChannel channel;
        private final Server server;
        private final InternalGrpcClients grpcClients;

        private GrpcFixture(Map<String, Entity> entitiesById) throws IOException {
            String serverName = InProcessServerBuilder.generateName();
            server =
                    InProcessServerBuilder.forName(serverName)
                            .directExecutor()
                            .addService(
                                    new CatalogServiceGrpc.CatalogServiceImplBase() {
                                        @Override
                                        public void batchGetEntities(
                                                BatchGetEntitiesRequest request,
                                                StreamObserver<BatchEntityResponse>
                                                        responseObserver) {
                                            BatchEntityResponse.Builder response =
                                                    BatchEntityResponse.newBuilder();
                                            for (String id : request.getIdsList()) {
                                                Entity entity = entitiesById.get(id);
                                                if (entity != null) {
                                                    response.addEntities(entity);
                                                }
                                            }
                                            responseObserver.onNext(response.build());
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
                                            responseObserver.onNext(
                                                    GetRelatedTechnologiesResponse
                                                            .getDefaultInstance());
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
