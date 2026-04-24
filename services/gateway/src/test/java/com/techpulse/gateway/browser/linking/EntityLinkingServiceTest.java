package com.techpulse.gateway.browser.linking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EntityLinkingServiceTest {
  private static final BrowserFacadeProperties.LinkingProperties LINKING_PROPERTIES =
      new BrowserFacadeProperties.LinkingProperties(true, 0.55d, 0.45d, 0.50d, 0.65d, 5);

  @Test
  void cadenceMentionWithUberContext_producesAnchorForCorrectEntity() {
    Entity cadenceService =
        entity("cadence_workflow_service", "Cadence Workflow Service", "service", 1.0f);
    Entity cadenceLanguage = entity("cadence_lang", "Cadence", "programming_language", 0.1f);
    AliasDictionaryService dictionary =
        dictionary(
            Map.of("cadence", List.of("cadence_workflow_service", "cadence_lang")),
            Map.of(
                "cadence",
                List.of(
                    candidate(
                        "cadence_workflow_service",
                        0.2f,
                        "canonical",
                        "body_allowed",
                        "service",
                        1.0f),
                    candidate(
                        "cadence_lang",
                        1.0f,
                        "canonical",
                        "body_allowed",
                        "programming_language",
                        0.1f))));

    EntityLinkingResult result =
        service(dictionary)
            .link(
                snapshot(
                    "Cadence Workflow Service at Uber",
                    "Uber runs Cadence Workflow Service for orchestration."),
                List.of(SignalSource.of("ac_title", 1.0d)),
                List.of(),
                Map.of(
                    cadenceService.getId(), cadenceService,
                    cadenceLanguage.getId(), cadenceLanguage),
                null,
                RequestContext.getDefaultInstance());

    assertThat(result.anchors())
        .extracting(Anchor::entityId)
        .contains("cadence_workflow_service")
        .doesNotContain("cadence_lang");
  }

  @Test
  void unknownTechSpanFromGliner_becomesUnresolvedTechSpan() {
    AliasDictionaryService dictionary = dictionary(Map.of(), Map.of());

    EntityLinkingResult result =
        service(dictionary)
            .link(
                snapshot("", "VectorDBX indexes embeddings."),
                List.of(),
                List.of(new NerSidecarClient.SpanHit("VectorDBX", "software tool", 0.91d, 0, 8)),
                Map.of(),
                null,
                RequestContext.getDefaultInstance());

    assertThat(result.unresolvedTechEntities())
        .singleElement()
        .satisfies(span -> assertThat(span.surface()).isEqualTo("VectorDBX"));
    assertThat(result.mentions().get(0).candidates())
        .extracting(Candidate::entityId)
        .contains(SentinelEntities.UNKNOWN_TECH_ENTITY_ID, SentinelEntities.NO_ENTITY_ID);
  }

  @Test
  void bodyOnlySingleMention_doesNotAnchor() {
    Entity react = entity("react", "React", "framework", 1.0f);
    AliasDictionaryService dictionary =
        dictionary(
            Map.of("react", List.of("react")),
            Map.of(
                "react",
                List.of(candidate("react", 0.0f, "canonical", "body_allowed", "framework", 1.0f))));

    EntityLinkingResult result =
        service(dictionary)
            .link(
                snapshot("", "We use React in this component."),
                List.of(SignalSource.of("ac_body", 1.0d)),
                List.of(),
                Map.of("react", react),
                null,
                RequestContext.getDefaultInstance());

    assertThat(result.anchors()).isEmpty();
  }

  @Test
  void titleMatch_promotesToAnchor() {
    Entity react = entity("react", "React", "framework", 1.0f);
    AliasDictionaryService dictionary =
        dictionary(
            Map.of("react", List.of("react")),
            Map.of(
                "react",
                List.of(candidate("react", 0.0f, "canonical", "body_allowed", "framework", 1.0f))));

    EntityLinkingResult result =
        service(dictionary)
            .link(
                snapshot("React hooks guide", "Hooks are covered in the guide."),
                List.of(SignalSource.of("ac_title", 1.0d)),
                List.of(),
                Map.of("react", react),
                null,
                RequestContext.getDefaultInstance());

    assertThat(result.anchors())
        .singleElement()
        .satisfies(
            anchor -> {
              assertThat(anchor.entityId()).isEqualTo("react");
              assertThat(anchor.confidence()).isGreaterThanOrEqualTo(0.5f);
            });
  }

  private static EntityLinkingService service(AliasDictionaryService dictionary) {
    return new EntityLinkingService(
        dictionary, new MentionClassifier(LINKING_PROPERTIES), LINKING_PROPERTIES);
  }

  private static AliasDictionaryService dictionary(
      Map<String, List<String>> aliases,
      Map<String, List<AliasDictionaryService.EntityCandidate>> candidates) {
    AliasDictionaryService dictionary = mock(AliasDictionaryService.class);
    when(dictionary.patternToEntityIds()).thenReturn(aliases);
    when(dictionary.aliasCandidates(anyString()))
        .thenAnswer(
            invocation -> candidates.getOrDefault(normalize(invocation.getArgument(0)), List.of()));
    return dictionary;
  }

  private static AliasDictionaryService.EntityCandidate candidate(
      String entityId,
      float ambiguity,
      String aliasKind,
      String matchPolicy,
      String entityType,
      float techRelevance) {
    return new AliasDictionaryService.EntityCandidate(
        entityId, ambiguity, aliasKind, matchPolicy, entityType, techRelevance);
  }

  private static Entity entity(
      String id, String canonicalName, String entityType, float techRelevanceScore) {
    return Entity.newBuilder()
        .setId(id)
        .setCanonicalName(canonicalName)
        .setEntityType(entityType)
        .setTechRelevanceScore(techRelevanceScore)
        .setQualityScore(0.9f)
        .build();
  }

  private static BrowserAnnotateRequest.PageSnapshot snapshot(String title, String body) {
    return new BrowserAnnotateRequest.PageSnapshot(
        "https://example.com",
        "https://example.com",
        "example.com",
        title,
        body,
        List.of(),
        List.of(),
        "",
        "hash",
        null);
  }

  private static String normalize(String value) {
    return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
