package com.techpulse.gateway.browser.linking;

import com.techpulse.gateway.browser.BrowserFacadeProperties.LinkingProperties;
import com.techpulse.gateway.browser.TopicFitService;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class EntityLinkingService {
  private static final int CONTEXT_RADIUS_CHARS = 80;
  private static final int NEARBY_RADIUS_CHARS = 80;
  private static final double ZONE_DIVERSITY_BONUS_STEP = 0.10d;
  private static final double ZONE_DIVERSITY_BONUS_CAP = 1.20d;
  private static final double CORROBORATION_BONUS_STEP = 0.10d;
  private static final double CORROBORATION_BONUS_CAP = 1.30d;
  private static final double BODY_ONLY_SINGLE_MENTION_MULTIPLIER = 0.75d;

  private final AliasDictionaryService aliasDictionary;
  private final MentionClassifier classifier;
  private final LinkingProperties properties;

  public EntityLinkingService(
      AliasDictionaryService aliasDictionary,
      MentionClassifier classifier,
      LinkingProperties properties) {
    this.aliasDictionary = aliasDictionary;
    this.classifier = classifier;
    this.properties = properties;
  }

  public EntityLinkingResult link(
      BrowserAnnotateRequest.PageSnapshot snapshot,
      List<SignalSource> acSignals,
      List<NerSidecarClient.SpanHit> nerSpans,
      Map<String, Entity> hydratedEntities,
      TopicFitService topicFit,
      RequestContext context) {
    if (snapshot == null) {
      return new EntityLinkingResult(List.of(), List.of(), List.of());
    }

    List<RawMention> rawMentions = collectMentions(snapshot, nerSpans);
    if (rawMentions.isEmpty()) {
      return new EntityLinkingResult(List.of(), List.of(), List.of());
    }

    Map<String, Integer> mentionCountBySurface = mentionCounts(rawMentions);
    Map<String, Integer> zoneDiversityBySurface = zoneDiversity(rawMentions);
    Set<String> entityIds = candidateEntityIds(rawMentions);
    Map<String, Double> topicFitScores =
        topicFit == null || entityIds.isEmpty()
            ? Map.of()
            : topicFit.fitScores(pageText(snapshot), entityIds, context);

    List<Mention> mentions = new ArrayList<>();
    for (RawMention raw : rawMentions) {
      mentions.add(
          toMention(
              raw,
              rawMentions,
              mentionCountBySurface.getOrDefault(raw.normalizedSurface(), 1),
              zoneDiversityBySurface.getOrDefault(raw.normalizedSurface(), 1),
              topicFitScores,
              hydratedEntities == null ? Map.of() : hydratedEntities));
    }

    List<Anchor> anchors = anchors(mentions);
    List<UnresolvedTechSpan> unresolvedTechSpans = unresolvedTechSpans(mentions);
    return new EntityLinkingResult(
        List.copyOf(mentions), List.copyOf(anchors), List.copyOf(unresolvedTechSpans));
  }

  private List<RawMention> collectMentions(
      BrowserAnnotateRequest.PageSnapshot snapshot, List<NerSidecarClient.SpanHit> nerSpans) {
    Map<MentionKey, RawMention> mentions = new LinkedHashMap<>();
    List<ZoneText> zones = zones(snapshot);
    for (String alias : aliasDictionary.patternToEntityIds().keySet()) {
      if (alias == null || alias.isBlank()) {
        continue;
      }
      Pattern pattern = wholeAliasPattern(alias);
      for (ZoneText zone : zones) {
        Matcher matcher = pattern.matcher(zone.text());
        while (matcher.find()) {
          int start = zone.offset() + matcher.start();
          int end = zone.offset() + matcher.end();
          String surface = zone.text().substring(matcher.start(), matcher.end());
          MentionKey key = new MentionKey(normalize(surface), start, end);
          mentions.putIfAbsent(
              key,
              new RawMention(
                  surface,
                  normalize(surface),
                  zone.zone(),
                  start,
                  end,
                  context(zone.text(), matcher.start(), matcher.end()),
                  false,
                  0.0d));
        }
      }
    }

    if (nerSpans != null) {
      for (NerSidecarClient.SpanHit span : nerSpans) {
        if (span == null || span.text() == null || span.text().isBlank()) {
          continue;
        }
        MentionKey key = new MentionKey(normalize(span.text()), span.charStart(), span.charEnd());
        mentions.putIfAbsent(
            key,
            new RawMention(
                span.text(),
                normalize(span.text()),
                "body",
                Math.max(0, span.charStart()),
                Math.max(Math.max(0, span.charStart()), span.charEnd()),
                span.text(),
                true,
                span.score()));
      }
    }
    return List.copyOf(mentions.values());
  }

  private Mention toMention(
      RawMention raw,
      List<RawMention> rawMentions,
      int mentionCount,
      int zoneDiversity,
      Map<String, Double> topicFitScores,
      Map<String, Entity> hydratedEntities) {
    List<AliasDictionaryService.EntityCandidate> aliasCandidates =
        aliasDictionary.aliasCandidates(raw.surface());
    List<Candidate> scored = new ArrayList<>();
    double bestCatalogScore = 0.0d;

    for (AliasDictionaryService.EntityCandidate aliasCandidate : aliasCandidates) {
      Entity entity = hydratedEntities.get(aliasCandidate.entityId());
      Candidate base =
          new Candidate(
              aliasCandidate.entityId(),
              label(aliasCandidate.entityId(), entity),
              0.0f,
              Candidate.Decision.UNLINKED,
              List.of());
      Candidate scoredCandidate =
          classifier.score(
              raw.toMention(List.of()),
              base,
              new MentionClassifier.Features(
                  aliasCandidate.ambiguityScore(),
                  aliasCandidate.aliasKind(),
                  aliasCandidate.matchPolicy(),
                  firstNonBlank(aliasCandidate.entityType(), entityType(entity)),
                  techRelevance(aliasCandidate, entity),
                  raw.zone(),
                  mentionCount,
                  zoneDiversity,
                  surroundingTechCount(raw, rawMentions),
                  topicFitScores.get(aliasCandidate.entityId())));
      if (raw.gliner()) {
        List<String> reasons = new ArrayList<>(scoredCandidate.reasonCodes());
        reasons.add("gliner_span");
        scoredCandidate =
            new Candidate(
                scoredCandidate.entityId(),
                scoredCandidate.label(),
                scoredCandidate.score(),
                scoredCandidate.decision(),
                List.copyOf(reasons));
      }
      scored.add(scoredCandidate);
      bestCatalogScore = Math.max(bestCatalogScore, scoredCandidate.score());
    }

    if (raw.gliner() && aliasCandidates.isEmpty()) {
      scored.add(
          new Candidate(
              SentinelEntities.UNKNOWN_TECH_ENTITY_ID,
              raw.surface(),
              (float) Math.max(0.55d, Math.min(1.0d, raw.nerScore())),
              Candidate.Decision.LINKED,
              List.of("unknown_tech_entity", "gliner_span")));
    }

    // Per-mention disambiguation: when an ambiguity set has multiple
    // candidates above the link-score ceiling, only the top one is LINKED.
    // The rest get demoted to UNLINKED — a mention can only refer to ONE
    // real-world entity. Without this, e.g. Cadence-the-language and
    // Cadence-Workflow-Service would both anchor on a Cadence page.
    scored = disambiguateCatalogCandidates(scored);

    scored.add(noEntityCandidate(bestCatalogScore, aliasCandidates.isEmpty()));
    scored.sort(
        Comparator.comparing(
                (Candidate candidate) -> isRetainedSentinel(candidate.entityId()) ? 1 : 0)
            .thenComparing(Candidate::score, Comparator.reverseOrder())
            .thenComparing(Candidate::entityId));
    List<Candidate> pruned = prune(scored);
    return raw.toMention(pruned);
  }

  private Candidate noEntityCandidate(double bestCatalogScore, boolean noCatalogCandidate) {
    double score = noCatalogCandidate ? 1.0d : 1.0d - bestCatalogScore;
    Candidate.Decision decision =
        noCatalogCandidate || bestCatalogScore < properties.linkScoreCeiling()
            ? Candidate.Decision.LINKED
            : Candidate.Decision.UNLINKED;
    return new Candidate(
        SentinelEntities.NO_ENTITY_ID,
        "No entity",
        (float) Math.max(0.0d, Math.min(1.0d, score)),
        decision,
        List.of(noCatalogCandidate ? "no_catalog_candidate" : "catalog_candidate_linked"));
  }

  /**
   * Among catalog candidates for a single mention, only the highest-scoring
   * LINKED one keeps its LINKED decision. The rest are demoted to UNLINKED
   * with a {@code disambiguated_off} reason. Sentinels (NO_ENTITY,
   * UNKNOWN_TECH_ENTITY) are untouched.
   */
  private List<Candidate> disambiguateCatalogCandidates(List<Candidate> candidates) {
    Candidate topLinkedCatalog = null;
    for (Candidate candidate : candidates) {
      if (isRetainedSentinel(candidate.entityId())) {
        continue;
      }
      if (candidate.decision() != Candidate.Decision.LINKED) {
        continue;
      }
      if (topLinkedCatalog == null || candidate.score() > topLinkedCatalog.score()) {
        topLinkedCatalog = candidate;
      }
    }
    if (topLinkedCatalog == null) {
      return candidates;
    }
    List<Candidate> result = new ArrayList<>(candidates.size());
    for (Candidate candidate : candidates) {
      if (isRetainedSentinel(candidate.entityId())
          || candidate == topLinkedCatalog
          || candidate.decision() != Candidate.Decision.LINKED) {
        result.add(candidate);
        continue;
      }
      List<String> reasons = new ArrayList<>(candidate.reasonCodes());
      reasons.add("disambiguated_off");
      result.add(
          new Candidate(
              candidate.entityId(),
              candidate.label(),
              candidate.score(),
              Candidate.Decision.UNLINKED,
              List.copyOf(reasons)));
    }
    return result;
  }

  private List<Candidate> prune(List<Candidate> candidates) {
    List<Candidate> retained = new ArrayList<>();
    Set<String> retainedIds = new LinkedHashSet<>();
    for (Candidate candidate : candidates) {
      if (retained.size() < properties.topKCandidatesPerMention()
          || isRetainedSentinel(candidate.entityId())) {
        if (retainedIds.add(candidate.entityId())) {
          retained.add(candidate);
        }
      }
    }
    for (Candidate candidate : candidates) {
      if (isRetainedSentinel(candidate.entityId()) && retainedIds.add(candidate.entityId())) {
        retained.add(candidate);
      }
    }
    retained.sort(
        Comparator.comparing(Candidate::score).reversed().thenComparing(Candidate::entityId));
    return List.copyOf(retained);
  }

  private List<Anchor> anchors(List<Mention> mentions) {
    Map<String, List<MentionCandidate>> linkedByEntity = new LinkedHashMap<>();
    for (Mention mention : mentions) {
      for (Candidate candidate : mention.candidates()) {
        if (candidate.decision() == Candidate.Decision.LINKED
            && !isRetainedSentinel(candidate.entityId())) {
          linkedByEntity
              .computeIfAbsent(candidate.entityId(), ignored -> new ArrayList<>())
              .add(new MentionCandidate(mention, candidate));
        }
      }
    }

    List<Anchor> anchors = new ArrayList<>();
    for (Map.Entry<String, List<MentionCandidate>> entry : linkedByEntity.entrySet()) {
      List<MentionCandidate> linked = entry.getValue();
      double averageScore =
          linked.stream().mapToDouble(value -> value.candidate().score()).average().orElse(0.0d);
      long zoneDiversity = linked.stream().map(value -> value.mention().zone()).distinct().count();
      double zoneDiversityBonus =
          Math.min(
              ZONE_DIVERSITY_BONUS_CAP,
              1.0d + Math.max(0, zoneDiversity - 1) * ZONE_DIVERSITY_BONUS_STEP);
      boolean hasTitleOrHeading =
          linked.stream().anyMatch(value -> isTitleOrHeading(value.mention().zone()));
      double corroborationBonus =
          linked.size() == 1 && !hasTitleOrHeading
              ? BODY_ONLY_SINGLE_MENTION_MULTIPLIER
              : Math.min(
                  CORROBORATION_BONUS_CAP,
                  1.0d + Math.max(0, linked.size() - 1) * CORROBORATION_BONUS_STEP);
      double confidence = clamp(averageScore * zoneDiversityBonus * corroborationBonus);
      double floor =
          hasTitleOrHeading
              ? properties.anchorConfidenceFloor()
              : properties.anchorConfidenceFloorBodyOnly();
      if (confidence >= floor) {
        anchors.add(
            new Anchor(
                entry.getKey(),
                (float) confidence,
                linked.stream().map(value -> value.mention().surface()).distinct().toList(),
                linked.stream().map(MentionCandidate::mention).distinct().toList()));
      }
    }
    anchors.sort(
        Comparator.comparing(Anchor::confidence).reversed().thenComparing(Anchor::entityId));
    return anchors;
  }

  private List<UnresolvedTechSpan> unresolvedTechSpans(List<Mention> mentions) {
    List<UnresolvedTechSpan> unresolved = new ArrayList<>();
    for (Mention mention : mentions) {
      boolean hasGlinerEvidence =
          mention.candidates().stream()
              .anyMatch(candidate -> candidate.reasonCodes().contains("gliner_span"));
      if (!hasGlinerEvidence) {
        continue;
      }
      boolean hasLinkedCatalog =
          mention.candidates().stream()
              .anyMatch(
                  candidate ->
                      !isRetainedSentinel(candidate.entityId())
                          && candidate.decision() == Candidate.Decision.LINKED);
      if (!hasLinkedCatalog) {
        unresolved.add(
            new UnresolvedTechSpan(
                mention.surface(),
                mention.spanStart(),
                mention.spanEnd(),
                List.of("gliner_span", "no_catalog_link")));
      }
    }
    return List.copyOf(unresolved);
  }

  private int surroundingTechCount(RawMention raw, List<RawMention> rawMentions) {
    int count = 0;
    for (RawMention other : rawMentions) {
      if (other == raw || !raw.zone().equals(other.zone())) {
        continue;
      }
      if (Math.abs(other.spanStart() - raw.spanStart()) <= NEARBY_RADIUS_CHARS) {
        count++;
      }
    }
    return count;
  }

  private Set<String> candidateEntityIds(List<RawMention> rawMentions) {
    Set<String> entityIds = new LinkedHashSet<>();
    for (RawMention raw : rawMentions) {
      for (AliasDictionaryService.EntityCandidate candidate :
          aliasDictionary.aliasCandidates(raw.surface())) {
        entityIds.add(candidate.entityId());
      }
    }
    return entityIds;
  }

  private static Map<String, Integer> mentionCounts(List<RawMention> rawMentions) {
    Map<String, Integer> counts = new HashMap<>();
    for (RawMention raw : rawMentions) {
      counts.merge(raw.normalizedSurface(), 1, Integer::sum);
    }
    return counts;
  }

  private static Map<String, Integer> zoneDiversity(List<RawMention> rawMentions) {
    Map<String, Set<String>> zones = new HashMap<>();
    for (RawMention raw : rawMentions) {
      zones.computeIfAbsent(raw.normalizedSurface(), ignored -> new HashSet<>()).add(raw.zone());
    }
    Map<String, Integer> diversity = new HashMap<>();
    for (Map.Entry<String, Set<String>> entry : zones.entrySet()) {
      diversity.put(entry.getKey(), entry.getValue().size());
    }
    return diversity;
  }

  private static List<ZoneText> zones(BrowserAnnotateRequest.PageSnapshot snapshot) {
    List<ZoneText> zones = new ArrayList<>();
    int offset = 0;
    if (!safe(snapshot.title()).isBlank()) {
      String text = snapshot.title();
      zones.add(new ZoneText("title", text, offset));
      offset += text.length() + 1;
    }
    if (snapshot.headings() != null) {
      for (BrowserAnnotateRequest.PageHeading heading : snapshot.headings()) {
        if (heading == null || safe(heading.text()).isBlank()) {
          continue;
        }
        zones.add(new ZoneText("heading", heading.text(), offset));
        offset += heading.text().length() + 1;
      }
    }
    if (!safe(snapshot.visibleText()).isBlank()) {
      String text = snapshot.visibleText();
      zones.add(new ZoneText("body", text, offset));
      offset += text.length() + 1;
    }
    if (!safe(snapshot.selectedText()).isBlank()) {
      zones.add(new ZoneText("selection", snapshot.selectedText(), offset));
    }
    return zones;
  }

  private static Pattern wholeAliasPattern(String alias) {
    return Pattern.compile("(?iu)(?<![\\p{Alnum}_])" + Pattern.quote(alias) + "(?![\\p{Alnum}_])");
  }

  private static String context(String text, int start, int end) {
    int contextStart = Math.max(0, start - CONTEXT_RADIUS_CHARS);
    int contextEnd = Math.min(text.length(), end + CONTEXT_RADIUS_CHARS);
    return text.substring(contextStart, contextEnd);
  }

  private static String pageText(BrowserAnnotateRequest.PageSnapshot snapshot) {
    List<String> parts = new ArrayList<>();
    if (!safe(snapshot.title()).isBlank()) {
      parts.add(snapshot.title());
    }
    if (snapshot.headings() != null) {
      for (BrowserAnnotateRequest.PageHeading heading : snapshot.headings()) {
        if (heading != null && !safe(heading.text()).isBlank()) {
          parts.add(heading.text());
        }
      }
    }
    if (!safe(snapshot.visibleText()).isBlank()) {
      parts.add(snapshot.visibleText());
    }
    if (!safe(snapshot.selectedText()).isBlank()) {
      parts.add(snapshot.selectedText());
    }
    return String.join("\n", parts);
  }

  private static String label(String entityId, Entity entity) {
    return entity == null
        ? entityId
        : firstNonBlank(entity.getCanonicalName(), entity.getName(), entityId);
  }

  private static String entityType(Entity entity) {
    return entity == null ? "unknown" : entity.getEntityType();
  }

  private static double techRelevance(
      AliasDictionaryService.EntityCandidate candidate, Entity entity) {
    if (candidate.techRelevanceScore() > 0.0f) {
      return candidate.techRelevanceScore();
    }
    return entity == null ? 0.0d : entity.getTechRelevanceScore();
  }

  private static String firstNonBlank(String first, String second) {
    return !safe(first).isBlank() ? first : second;
  }

  private static String firstNonBlank(String first, String second, String third) {
    if (!safe(first).isBlank()) {
      return first;
    }
    return !safe(second).isBlank() ? second : third;
  }

  private static boolean isTitleOrHeading(String zone) {
    return "title".equals(zone) || "heading".equals(zone);
  }

  private static boolean isRetainedSentinel(String entityId) {
    return SentinelEntities.NO_ENTITY_ID.equals(entityId)
        || SentinelEntities.UNKNOWN_TECH_ENTITY_ID.equals(entityId);
  }

  private static double clamp(double value) {
    if (!Double.isFinite(value)) {
      return 0.0d;
    }
    return Math.max(0.0d, Math.min(1.0d, value));
  }

  private static String normalize(String value) {
    return safe(value).replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
  }

  private static String safe(String value) {
    return value == null ? "" : value;
  }

  private record ZoneText(String zone, String text, int offset) {}

  private record MentionKey(String surface, int spanStart, int spanEnd) {}

  private record MentionCandidate(Mention mention, Candidate candidate) {}

  private record RawMention(
      String surface,
      String normalizedSurface,
      String zone,
      int spanStart,
      int spanEnd,
      String context,
      boolean gliner,
      double nerScore) {
    private Mention toMention(List<Candidate> candidates) {
      return new Mention(surface, zone, spanStart, spanEnd, context, candidates);
    }
  }
}
