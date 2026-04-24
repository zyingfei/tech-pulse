package com.techpulse.gateway.browser.linking;

import com.techpulse.gateway.browser.BrowserFacadeProperties.LinkingProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class MentionClassifier {
  private static final double BASE_SCORE = 0.50d;

  /** Zone evidence is strongest when the mention appears where page authors name the topic. */
  private static final double W_ZONE_TITLE = 0.35d;

  /** Repeated mention across zones is stronger than a body-only incidental match. */
  private static final double W_ZONE_BODY_DIVERSE = 0.20d;

  /** Body generic-word matches are usually language, not entity references. */
  private static final double W_BODY_ONLY_GENERIC = -0.30d;

  /** A single body company mention is often prose rather than a technology anchor. */
  private static final double W_BODY_ONLY_COMPANY = -0.10d;

  /** Package aliases are explicit technology evidence and can rescue short names. */
  private static final double W_PACKAGE_ALIAS = 0.25d;

  /** Repository aliases are explicit technology evidence. */
  private static final double W_REPO_ALIAS = 0.20d;

  /** Acronyms are useful but weaker than package or repository aliases. */
  private static final double W_ACRONYM_ALIAS = 0.15d;

  /** Common-word aliases are high-risk in body text. */
  private static final double W_COMMON_WORD_ALIAS = -0.40d;

  /** Alias ambiguity is a linear penalty from the catalog enrichment pipeline. */
  private static final double W_AMBIGUITY_PENALTY = -0.50d;

  /** Catalog-level technology relevance is a positive prior. */
  private static final double W_TECH_RELEVANCE_BONUS = 0.30d;

  /** Title/heading-only aliases should not be promoted from body matches. */
  private static final double W_MATCH_POLICY_BODY_BAD = -0.50d;

  /** Nearby technology mentions provide local context, capped by the classifier. */
  private static final double W_SURROUNDING_TECH = 0.10d;

  /** Page/topic embedding fit is an optional positive feature. Missing fit is neutral. */
  private static final double W_TOPIC_FIT = 0.20d;

  private static final int SURROUNDING_TECH_CAP = 3;

  private final LinkingProperties properties;
  private final double topicFitWeight;

  @Autowired
  public MentionClassifier(LinkingProperties properties) {
    this(properties, W_TOPIC_FIT);
  }

  MentionClassifier(LinkingProperties properties, double topicFitWeight) {
    this.properties = properties;
    this.topicFitWeight = topicFitWeight;
  }

  public MentionClassifier() {
    this(defaultProperties());
  }

  public Candidate score(Mention mention, Candidate candidate, Features features) {
    double score = BASE_SCORE;
    List<String> reasons = new ArrayList<>();

    if (isTitleOrHeading(features.zone())) {
      score += W_ZONE_TITLE;
      reasons.add("zone_title");
    }
    if (features.zoneDiversity() >= 2) {
      score += W_ZONE_BODY_DIVERSE;
      reasons.add("zone_diverse");
    }
    if ("body".equals(features.zone()) && "generic_word".equals(features.entityType())) {
      score += W_BODY_ONLY_GENERIC;
      reasons.add("body_only_generic_word");
    }
    if ("body".equals(features.zone())
        && "company".equals(features.entityType())
        && features.mentionCount() < 2) {
      score += W_BODY_ONLY_COMPANY;
      reasons.add("body_only_company_single_mention");
    }
    if ("package".equals(features.aliasKind())) {
      score += W_PACKAGE_ALIAS;
      reasons.add("package_alias");
    }
    if ("repo".equals(features.aliasKind())) {
      score += W_REPO_ALIAS;
      reasons.add("repo_alias");
    }
    if ("acronym".equals(features.aliasKind())) {
      score += W_ACRONYM_ALIAS;
      reasons.add("acronym_alias");
    }
    if ("common_word".equals(features.aliasKind())) {
      score += W_COMMON_WORD_ALIAS;
      reasons.add("common_word_alias");
      if ("body".equals(features.zone())) {
        reasons.add("body_only_common_word");
      }
    }
    if (features.aliasAmbiguityScore() > 0.0d) {
      score += W_AMBIGUITY_PENALTY * clamp(features.aliasAmbiguityScore());
      reasons.add(features.aliasAmbiguityScore() >= 0.75d ? "high_ambiguity" : "alias_ambiguity");
    }
    if (features.techRelevanceScore() > 0.0d) {
      score += W_TECH_RELEVANCE_BONUS * clamp(features.techRelevanceScore());
      reasons.add("tech_relevance");
    }
    if ("title_heading_only".equals(features.matchPolicy()) && "body".equals(features.zone())) {
      score += W_MATCH_POLICY_BODY_BAD;
      reasons.add("match_policy_title_heading_only_body");
    }
    if (features.surroundingTechCount() > 0) {
      score += W_SURROUNDING_TECH * Math.min(features.surroundingTechCount(), SURROUNDING_TECH_CAP);
      reasons.add("surrounding_tech");
    }
    if (features.topicFit() != null) {
      score += topicFitWeight * clamp(features.topicFit());
      reasons.add("topic_fit");
    } else {
      reasons.add("topic_fit_absent");
    }

    double clamped = clamp(score);
    Candidate.Decision decision =
        clamped < properties.linkScoreCeiling()
            ? Candidate.Decision.UNLINKED
            : Candidate.Decision.LINKED;
    if (clamped >= properties.linkScoreCeiling() && clamped < properties.linkScoreFloor()) {
      reasons.add("low_confidence_link");
    }
    return new Candidate(
        candidate.entityId(), candidate.label(), (float) clamped, decision, List.copyOf(reasons));
  }

  private static boolean isTitleOrHeading(String zone) {
    return "title".equals(zone) || "heading".equals(zone);
  }

  private static double clamp(double value) {
    if (!Double.isFinite(value)) {
      return 0.0d;
    }
    return Math.max(0.0d, Math.min(1.0d, value));
  }

  private static LinkingProperties defaultProperties() {
    return new LinkingProperties(true, 0.55d, 0.45d, 0.50d, 0.65d, 5);
  }

  public record Features(
      double aliasAmbiguityScore,
      String aliasKind,
      String matchPolicy,
      String entityType,
      double techRelevanceScore,
      String zone,
      int mentionCount,
      int zoneDiversity,
      int surroundingTechCount,
      Double topicFit) {
    public Features {
      aliasKind = normalize(aliasKind, "unknown");
      matchPolicy = normalize(matchPolicy, "body_allowed");
      entityType = normalize(entityType, "unknown");
      zone = normalize(zone, "body");
      mentionCount = Math.max(1, mentionCount);
      zoneDiversity = Math.max(1, zoneDiversity);
      surroundingTechCount = Math.max(0, surroundingTechCount);
    }

    private static String normalize(String value, String fallback) {
      return value == null || value.isBlank() ? fallback : value.trim();
    }
  }
}
