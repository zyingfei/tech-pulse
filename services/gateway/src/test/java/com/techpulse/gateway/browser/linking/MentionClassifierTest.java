package com.techpulse.gateway.browser.linking;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MentionClassifierTest {
  private final MentionClassifier classifier = new MentionClassifier();

  @Test
  void zoneTitle_boostsLinkScore() {
    Candidate scored =
        score(features("canonical", "body_allowed", "framework", "title", 0.0d, 0.5d));

    assertThat(scored.score()).isGreaterThanOrEqualTo(0.55f);
    assertThat(scored.decision()).isEqualTo(Candidate.Decision.LINKED);
    assertThat(scored.reasonCodes()).contains("zone_title");
  }

  @Test
  void bodyOnlyGenericWord_drivesToUnlinked() {
    Candidate scored =
        score(features("common_word", "body_allowed", "generic_word", "body", 0.2d, 0.0d));

    assertThat(scored.score()).isLessThan(0.45f);
    assertThat(scored.decision()).isEqualTo(Candidate.Decision.UNLINKED);
    assertThat(scored.reasonCodes())
        .contains("body_only_generic_word", "common_word_alias", "body_only_common_word");
  }

  @Test
  void highAmbiguity_drivesToUnlinked() {
    Candidate scored = score(features("canonical", "body_allowed", "service", "body", 1.0d, 0.1d));

    assertThat(scored.score()).isLessThan(0.45f);
    assertThat(scored.decision()).isEqualTo(Candidate.Decision.UNLINKED);
    assertThat(scored.reasonCodes()).contains("high_ambiguity");
  }

  @Test
  void packageAliasKind_rescuesLinkScore() {
    Candidate scored = score(features("package", "body_allowed", "framework", "body", 0.4d, 0.8d));

    assertThat(scored.score()).isGreaterThanOrEqualTo(0.55f);
    assertThat(scored.decision()).isEqualTo(Candidate.Decision.LINKED);
    assertThat(scored.reasonCodes()).contains("package_alias");
  }

  @Test
  void matchPolicyTitleHeadingOnlyInBody_drivesToUnlinked() {
    Candidate scored =
        score(features("canonical", "title_heading_only", "tool", "body", 0.0d, 0.4d));

    assertThat(scored.score()).isLessThan(0.45f);
    assertThat(scored.decision()).isEqualTo(Candidate.Decision.UNLINKED);
    assertThat(scored.reasonCodes()).contains("match_policy_title_heading_only_body");
  }

  @Test
  void topicFitAbsent_doesNotPenalize() {
    Candidate absent =
        score(features("canonical", "body_allowed", "library", "body", 0.0d, 0.8d, null));
    Candidate zero =
        score(features("canonical", "body_allowed", "library", "body", 0.0d, 0.8d, 0.0d));

    assertThat(absent.score()).isEqualTo(zero.score());
    assertThat(absent.reasonCodes()).contains("topic_fit_absent");
  }

  private Candidate score(MentionClassifier.Features features) {
    Mention mention = new Mention("Vue", features.zone(), 0, 3, "Vue", java.util.List.of());
    Candidate candidate =
        new Candidate("vue", "Vue", 0.0f, Candidate.Decision.UNLINKED, java.util.List.of());
    return classifier.score(mention, candidate, features);
  }

  private static MentionClassifier.Features features(
      String aliasKind,
      String matchPolicy,
      String entityType,
      String zone,
      double ambiguity,
      double techRelevance) {
    return features(aliasKind, matchPolicy, entityType, zone, ambiguity, techRelevance, null);
  }

  private static MentionClassifier.Features features(
      String aliasKind,
      String matchPolicy,
      String entityType,
      String zone,
      double ambiguity,
      double techRelevance,
      Double topicFit) {
    return new MentionClassifier.Features(
        ambiguity, aliasKind, matchPolicy, entityType, techRelevance, zone, 1, 1, 0, topicFit);
  }
}
