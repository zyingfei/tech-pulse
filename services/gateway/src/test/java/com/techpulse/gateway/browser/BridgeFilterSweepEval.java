package com.techpulse.gateway.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.BridgeSurfaceProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.CorroborationProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.DenseRetrievalProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.browser.BrowserFacadeService;
import com.techpulse.gateway.browser.TopicFitService;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.quality.QualityRunReport;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Offline evaluation harness for {@code BrowserFacadeService.isBridgeSurfaceable}.
 *
 * <p>Runs the live filter method against a YAML fixture set ({@code
 * src/test/resources/eval/bridge-filter-fixtures.yaml}) across a grid of
 * {@link BridgeSurfaceProperties} configurations. Reports a matrix showing
 * which config produces the most correct decisions — keep-when-expected-keep,
 * drop-when-expected-drop — without deploying to alpha.
 *
 * <p>Runs in about 1 second via {@code ./gradlew :services:gateway:test --tests
 * "*BridgeFilterSweepEval*"}. Iterate on the filter logic or threshold
 * constants in {@link BrowserFacadeService}, re-run, see the updated score
 * matrix immediately.
 *
 * <p>Fixtures are the locked test set (per docs/testing.md); iterate via
 * filter logic changes, not fixture edits. Add a new fixture only when a new
 * regression class appears in live alpha probes.
 */
class BridgeFilterSweepEval {
    private static final String COMMAND =
            "JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :services:gateway:test "
                    + "--tests '*BridgeFilterSweepEval*'";

    @Test
    void sweepThresholds_printsScoreMatrix() throws IOException {
        List<Fixture> fixtures = loadFixtures();
        assertThat(fixtures).as("fixtures loaded").isNotEmpty();

        List<Config> configs =
                List.of(
                        new Config("default (v128)", 0.0f, 0.8f),
                        new Config("loose qs=0.0 maxAmb=0.9", 0.0f, 0.9f),
                        new Config("strict qs=0.3 maxAmb=0.5", 0.3f, 0.5f),
                        new Config("medium qs=0.2 maxAmb=0.7", 0.2f, 0.7f));

        System.out.println();
        System.out.println("=== Bridge filter sweep — score matrix ===");
        System.out.printf(
                "%-55s", "fixture / config → expected");
        for (Config cfg : configs) {
            System.out.printf(" %-30s", cfg.name);
        }
        System.out.println();

        int[] configScores = new int[configs.size()];
        for (Fixture f : fixtures) {
            System.out.printf("%-40s %-14s", f.id, "[" + f.expected + "]");
            for (int i = 0; i < configs.size(); i++) {
                boolean kept = runFilter(f, configs.get(i));
                boolean expected = "keep".equals(f.expected);
                boolean correct = kept == expected;
                if (correct) configScores[i]++;
                String actual = kept ? "keep" : "drop";
                System.out.printf(" %-30s", actual + (correct ? " ✓" : " ✗"));
            }
            System.out.println();
        }
        System.out.println();
        System.out.printf("%-55s", "accuracy (higher is better):");
        for (int i = 0; i < configs.size(); i++) {
            System.out.printf(
                    " %-30s", configScores[i] + "/" + fixtures.size());
        }
        System.out.println();
        System.out.println();

        // The CI gate: the "default (v128)" config must correctly classify
        // at least 80% of the fixtures. When a new regression class joins
        // the locked set, bump this threshold ONLY after ensuring the filter
        // actually handles it — never by relaxing the bar.
        int baselineIdx = 0;
        int baselineScore = configScores[baselineIdx];
        double baselinePct = 100.0 * baselineScore / fixtures.size();
        System.out.printf(
                "Baseline (config '%s'): %d/%d = %.1f%%%n",
                configs.get(baselineIdx).name, baselineScore, fixtures.size(), baselinePct);
        Map<String, Object> scores = new LinkedHashMap<>();
        for (int i = 0; i < configs.size(); i++) {
            scores.put(configs.get(i).name, configScores[i]);
        }
        List<Map<String, Object>> regressions =
                baselinePct >= 80.0
                        ? List.of()
                        : List.of(
                                Map.of(
                                        "suite",
                                        "bridge_filter_sweep",
                                        "id",
                                        "baseline_accuracy",
                                        "severity",
                                        "high",
                                        "message",
                                        "Baseline bridge-filter accuracy "
                                                + baselinePct
                                                + " below 80.0"));
        QualityRunReport.write(
                "bridge_filter_sweep",
                "gateway",
                1,
                COMMAND,
                Map.of(
                        "fixtures",
                        fixtures.size(),
                        "configs",
                        configs.size(),
                        "baselineScore",
                        baselineScore,
                        "baselineAccuracyPct",
                        baselinePct,
                        "scoresByConfig",
                        scores),
                regressions,
                QualityRunReport.reportPath("bridge-filter-sweep.json"));
        assertThat(baselinePct)
                .as("baseline bridge-filter accuracy")
                .isGreaterThanOrEqualTo(80.0);
    }

    private boolean runFilter(Fixture fixture, Config cfg) {
        BridgeSurfaceProperties props =
                new BridgeSurfaceProperties(
                        true,
                        cfg.qualityScoreFloor,
                        cfg.maxAmbiguityScore,
                        Set.of("common_word", "generated"),
                        Set.of("never_surface", "debug_only", "title_heading_only"));
        BrowserFacadeService service = service(props);
        return service.isBridgeSurfaceable(fixture.entity, fixture.aliases);
    }

    private List<Fixture> loadFixtures() throws IOException {
        ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
        try (InputStream in =
                BridgeFilterSweepEval.class.getResourceAsStream(
                        "/eval/bridge-filter-fixtures.yaml")) {
            assertThat(in).as("fixture resource").isNotNull();
            Map<String, Object> doc = yaml.readValue(in, Map.class);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> raw = (List<Map<String, Object>>) doc.get("fixtures");
            List<Fixture> out = new ArrayList<>(raw.size());
            for (Map<String, Object> f : raw) {
                out.add(fromMap(f));
            }
            return out;
        }
    }

    @SuppressWarnings("unchecked")
    private Fixture fromMap(Map<String, Object> raw) {
        Map<String, Object> entityMap = (Map<String, Object>) raw.get("entity");
        Entity entity =
                Entity.newBuilder()
                        .setId((String) entityMap.getOrDefault("id", ""))
                        .setCanonicalName((String) entityMap.getOrDefault("canonical_name", ""))
                        .setEntityType((String) entityMap.getOrDefault("entity_type", ""))
                        .setTechRelevanceScore(
                                toFloat(entityMap.getOrDefault("tech_relevance_score", 0.0)))
                        .setQualityScore(
                                toFloat(entityMap.getOrDefault("quality_score", 0.0)))
                        .build();
        List<Map<String, Object>> aliases =
                (List<Map<String, Object>>) raw.getOrDefault("aliases", List.of());
        List<AliasEnrichment> aliasList = new ArrayList<>(aliases.size());
        for (Map<String, Object> a : aliases) {
            aliasList.add(
                    AliasEnrichment.newBuilder()
                            .setEntityId(entity.getId())
                            .setAliasText((String) a.getOrDefault("text", ""))
                            .setAliasKind((String) a.getOrDefault("kind", "unknown"))
                            .setMatchPolicy(
                                    (String) a.getOrDefault("match_policy", "body_allowed"))
                            .setSurfaceable(
                                    Boolean.TRUE.equals(a.getOrDefault("surfaceable", true)))
                            .setAmbiguityScore(
                                    toFloat(a.getOrDefault("ambiguity_score", 0.0)))
                            .build());
        }
        return new Fixture(
                (String) raw.get("id"),
                (String) raw.get("expected"),
                entity,
                aliasList);
    }

    private static float toFloat(Object value) {
        if (value instanceof Number n) {
            return n.floatValue();
        }
        return Float.parseFloat(String.valueOf(value));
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
                false, "", 500, 4000, 0.3d,
                List.of("software tool", "programming language"));
    }

    private record Fixture(
            String id, String expected, Entity entity, List<AliasEnrichment> aliases) {}

    private record Config(String name, float qualityScoreFloor, float maxAmbiguityScore) {}
}
