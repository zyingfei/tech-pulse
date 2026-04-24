package com.techpulse.gateway.browser.linking;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.techpulse.gateway.browser.BrowserFacadeProperties.LinkingProperties;
import com.techpulse.gateway.browser.linking.Candidate.Decision;
import com.techpulse.gateway.quality.QualityRunReport;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Offline evaluation harness for {@link MentionClassifier}.
 *
 * <p>Runs the live classifier against a YAML fixture set ({@code
 * src/test/resources/eval/mention-classifier-fixtures.yaml}) across a grid of
 * {@link LinkingProperties} configurations. Reports a matrix showing which
 * config produces the most correct LINKED vs UNLINKED decisions without
 * deploying to alpha.
 *
 * <p>Runs in seconds via {@code ./gradlew :services:gateway:test --tests
 * "*MentionClassifierSweepEval*"}. The fixture file is the locked test set;
 * iterate via classifier logic or threshold changes, not fixture edits, unless
 * a new live regression class appears.
 */
class MentionClassifierSweepEval {

  private static final double DEFAULT_TOPIC_FIT_WEIGHT = 0.20d;
  private static final String COMMAND =
      "JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :services:gateway:test --tests '*MentionClassifierSweepEval*'";

  @Test
  void sweepThresholds_printsScoreMatrix() throws IOException {
    List<Fixture> fixtures = loadFixtures();
    assertThat(fixtures).as("fixtures loaded").isNotEmpty();

    List<Config> configs =
        List.of(
            new Config(
                "default floor=.55 ceil=.45 tf=.20",
                0.55d,
                0.45d,
                DEFAULT_TOPIC_FIT_WEIGHT),
            new Config(
                "loose floor=.50 ceil=.40 tf=.20",
                0.50d,
                0.40d,
                DEFAULT_TOPIC_FIT_WEIGHT),
            new Config(
                "strict floor=.70 ceil=.60 tf=.20",
                0.70d,
                0.60d,
                DEFAULT_TOPIC_FIT_WEIGHT),
            new Config("topic_fit_required tf=.40", 0.55d, 0.45d, 0.40d));

    System.out.println();
    System.out.println("=== MentionClassifier sweep - score matrix ===");
    System.out.printf("%-58s", "fixture / config -> expected");
    for (Config cfg : configs) {
      System.out.printf(" %-34s", cfg.name);
    }
    System.out.println();

    int[] configScores = new int[configs.size()];
    for (Fixture fixture : fixtures) {
      System.out.printf("%-42s %-15s", fixture.id, "[" + fixture.expected + "]");
      for (int i = 0; i < configs.size(); i++) {
        Candidate scored = runClassifier(fixture, configs.get(i));
        boolean correct = scored.decision() == fixture.expected;
        if (correct) {
          configScores[i]++;
        }
        System.out.printf(
            " %-34s",
            scored.decision() + " " + formatScore(scored.score()) + (correct ? " ✓" : " ✗"));
      }
      System.out.println();
    }
    System.out.println();
    System.out.printf("%-58s", "accuracy (higher is better):");
    for (int i = 0; i < configs.size(); i++) {
      System.out.printf(" %-34s", configScores[i] + "/" + fixtures.size());
    }
    System.out.println();
    System.out.println();

    int baselineIdx = 0;
    int baselineScore = configScores[baselineIdx];
    double baselinePct = 100.0d * baselineScore / fixtures.size();
    System.out.printf(
        "Baseline (config '%s'): %d/%d = %.1f%%%n",
        configs.get(baselineIdx).name, baselineScore, fixtures.size(), baselinePct);
    Map<String, Object> scores = new LinkedHashMap<>();
    for (int i = 0; i < configs.size(); i++) {
      scores.put(configs.get(i).name, configScores[i]);
    }
    List<Map<String, Object>> regressions =
        baselinePct >= 80.0d
            ? List.of()
            : List.of(
                Map.of(
                    "suite",
                    "mention_classifier_sweep",
                    "id",
                    "baseline_accuracy",
                    "severity",
                    "high",
                    "message",
                    "Baseline mention-classifier accuracy " + baselinePct + " below 80.0"));
    QualityRunReport.write(
        "mention_classifier_sweep",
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
        QualityRunReport.reportPath("mention-classifier-sweep.json"));
    assertThat(baselinePct)
        .as("baseline mention-classifier accuracy")
        .isGreaterThanOrEqualTo(80.0d);
  }

  private Candidate runClassifier(Fixture fixture, Config config) {
    MentionClassifier classifier = new MentionClassifier(linking(config), config.topicFitWeight);
    Mention mention =
        new Mention(
            fixture.id,
            fixture.features.zone(),
            0,
            fixture.id.length(),
            fixture.id,
            List.of());
    Candidate candidate =
        new Candidate(fixture.id + "-entity", fixture.id, 0.0f, Decision.UNLINKED, List.of());
    return classifier.score(mention, candidate, fixture.features);
  }

  private static LinkingProperties linking(Config config) {
    return new LinkingProperties(
        true, config.linkScoreFloor, config.linkScoreCeiling, 0.50d, 0.65d, 5);
  }

  private List<Fixture> loadFixtures() throws IOException {
    ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
    try (InputStream in =
        MentionClassifierSweepEval.class.getResourceAsStream(
            "/eval/mention-classifier-fixtures.yaml")) {
      assertThat(in).as("fixture resource").isNotNull();
      Map<String, Object> doc = yaml.readValue(in, Map.class);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> raw = (List<Map<String, Object>>) doc.get("fixtures");
      List<Fixture> out = new ArrayList<>(raw.size());
      for (Map<String, Object> fixture : raw) {
        out.add(fromMap(fixture));
      }
      return out;
    }
  }

  @SuppressWarnings("unchecked")
  private Fixture fromMap(Map<String, Object> raw) {
    Map<String, Object> features = (Map<String, Object>) raw.get("features");
    MentionClassifier.Features classifierFeatures =
        new MentionClassifier.Features(
            toDouble(features.getOrDefault("alias_ambiguity_score", 0.0d)),
            (String) features.getOrDefault("alias_kind", "unknown"),
            (String) features.getOrDefault("match_policy", "body_allowed"),
            (String) features.getOrDefault("entity_type", "unknown"),
            toDouble(features.getOrDefault("tech_relevance_score", 0.0d)),
            (String) features.getOrDefault("zone", "body"),
            toInt(features.getOrDefault("mention_count", 1)),
            toInt(features.getOrDefault("zone_diversity", 1)),
            toInt(features.getOrDefault("surrounding_tech_count", 0)),
            toNullableDouble(features.get("topic_fit")));
    return new Fixture(
        (String) raw.get("id"),
        Decision.valueOf((String) raw.get("expected")),
        classifierFeatures);
  }

  private static String formatScore(float score) {
    return String.format("%.2f", score);
  }

  private static double toDouble(Object value) {
    if (value instanceof Number n) {
      return n.doubleValue();
    }
    return Double.parseDouble(String.valueOf(value));
  }

  private static Double toNullableDouble(Object value) {
    return value == null ? null : toDouble(value);
  }

  private static int toInt(Object value) {
    if (value instanceof Number n) {
      return n.intValue();
    }
    return Integer.parseInt(String.valueOf(value));
  }

  private record Fixture(String id, Decision expected, MentionClassifier.Features features) {}

  private record Config(
      String name, double linkScoreFloor, double linkScoreCeiling, double topicFitWeight) {}
}
