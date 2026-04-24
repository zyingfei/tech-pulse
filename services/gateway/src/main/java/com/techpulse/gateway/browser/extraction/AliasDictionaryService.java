package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.browser.linking.SentinelEntities;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.GetAliasEnrichmentRequest;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.ahocorasick.trie.Trie;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
public class AliasDictionaryService {
    private static final Logger log = LoggerFactory.getLogger(AliasDictionaryService.class);
    private static final String BODY_ALLOWED = "body_allowed";
    private static final String TITLE_HEADING_ONLY = "title_heading_only";

    private final InternalGrpcClients grpcClients;
    private final BrowserFacadeProperties properties;
    private final ExecutorService loaderExecutor =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "browser-alias-dictionary-loader");
                        thread.setDaemon(true);
                        return thread;
                    });

    private volatile DictionarySnapshot snapshot =
            new DictionarySnapshot(
                    emptyTrie(), emptyTrie(), Map.of(), Map.of(), Map.of(), Map.of());

    public AliasDictionaryService(
            InternalGrpcClients grpcClients, BrowserFacadeProperties properties) {
        this.grpcClients = grpcClients;
        this.properties = properties;
    }

    @PostConstruct
    void loadInitialDictionary() {
        loaderExecutor.submit(this::refreshDictionarySafely);
    }

    @Scheduled(fixedDelayString = "${techpulse.browser.ac.dictionary-refresh-seconds:3600}000")
    void scheduledRefresh() {
        refreshDictionarySafely();
    }

    public Optional<Trie> currentTrie() {
        return Optional.of(titleHeadingTrie());
    }

    public Trie bodyTrie() {
        return snapshot.bodyTrie();
    }

    public Trie titleHeadingTrie() {
        return snapshot.titleHeadingTrie();
    }

    /** Deprecated: use {@link #patternToEntityIds()} to retain ambiguity sets. */
    @Deprecated(forRemoval = false)
    public Map<String, String> patternToEntityId() {
        return snapshot.patternToEntityId();
    }

    public Map<String, List<String>> patternToEntityIds() {
        return snapshot.patternToEntityIds();
    }

    public List<EntityCandidate> aliasCandidates(String alias) {
        return snapshot.aliasCandidatesByPattern().getOrDefault(normalize(alias), List.of());
    }

    public Map<String, List<AliasEnrichment>> aliasEnrichmentByEntityId() {
        return snapshot.enrichmentByEntityId();
    }

    @PreDestroy
    void shutdown() {
        loaderExecutor.shutdownNow();
    }

    private void refreshDictionarySafely() {
        try {
            snapshot = buildSnapshot();
            log.info(
                    "browser alias dictionary refreshed with {} active patterns (governance={})",
                    snapshot.patternToEntityIds().size(),
                    properties.aliasGovernanceEnabled());
        } catch (Exception e) {
            log.warn("browser alias dictionary refresh failed: {}", e.getMessage());
        }
    }

    private DictionarySnapshot buildSnapshot() {
        CatalogServiceGrpc.CatalogServiceBlockingStub catalogStub =
                grpcClients.getCatalogServiceStub();
        if (catalogStub == null) {
            throw new IllegalStateException("catalog service stub unavailable");
        }

        Map<AliasKey, AliasEnrichment> enrichmentByAlias = new HashMap<>();
        Map<String, List<AliasEnrichment>> enrichmentByEntityId = new HashMap<>();
        for (AliasEnrichment alias :
                catalogStub
                        .getAliasEnrichment(
                                GetAliasEnrichmentRequest.newBuilder()
                                        .setContext(RequestContext.getDefaultInstance())
                                        .build())
                        .getAliasesList()) {
            enrichmentByAlias.put(
                    new AliasKey(alias.getEntityId(), normalize(alias.getAliasText())), alias);
            enrichmentByEntityId
                    .computeIfAbsent(alias.getEntityId(), id -> new ArrayList<>())
                    .add(alias);
        }
        Map<String, List<AliasEnrichment>> immutableEnrichmentByEntityId = new HashMap<>();
        for (Map.Entry<String, List<AliasEnrichment>> entry : enrichmentByEntityId.entrySet()) {
            immutableEnrichmentByEntityId.put(
                    entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        }

        Map<String, List<EntityCandidate>> patterns = new LinkedHashMap<>();
        Map<String, List<EntityCandidate>> bodyPatterns = new LinkedHashMap<>();
        Map<String, List<EntityCandidate>> titleHeadingPatterns = new LinkedHashMap<>();
        for (SearchHit hit : catalogStub.searchEntities(allEntitiesRequest()).getResultsList()) {
            Entity entity = hit.getEntity();
            // Canonical name, deprecated name, and id go through a
            // canonical-specific helper. When no technology_alias row exists
            // for the canonical text (common — not every catalog has a self-
            // alias row), there is no enrichment signal to consult. In that
            // case we fall back to a structural default: short canonicals
            // (<=4 chars) are suspicious by shape (could collide with common
            // English like "With" / "Make" / "Text") and default to
            // title_heading_only. Longer canonicals remain body_allowed.
            addCanonicalPattern(
                    patterns,
                    bodyPatterns,
                    titleHeadingPatterns,
                    entity.getCanonicalName(),
                    entity,
                    enrichmentByAlias.get(
                            new AliasKey(entity.getId(), normalize(entity.getCanonicalName()))));
            addCanonicalPattern(
                    patterns,
                    bodyPatterns,
                    titleHeadingPatterns,
                    entity.getName(),
                    entity,
                    enrichmentByAlias.get(
                            new AliasKey(entity.getId(), normalize(entity.getName()))));
            addCanonicalPattern(
                    patterns,
                    bodyPatterns,
                    titleHeadingPatterns,
                    entity.getId(),
                    entity,
                    enrichmentByAlias.get(new AliasKey(entity.getId(), normalize(entity.getId()))));
            for (String alias : entity.getAliasesList()) {
                addAliasPattern(
                        patterns,
                        bodyPatterns,
                        titleHeadingPatterns,
                        alias,
                        entity,
                        enrichmentByAlias.get(new AliasKey(entity.getId(), normalize(alias))));
            }
        }
        Map<String, List<EntityCandidate>> orderedPatterns = orderedCandidatesByPattern(patterns);
        Map<String, List<String>> patternToEntityIds = patternToEntityIds(orderedPatterns);
        return new DictionarySnapshot(
                buildTrie(bodyPatterns),
                buildTrie(titleHeadingPatterns),
                patternToEntityId(patternToEntityIds),
                patternToEntityIds,
                orderedPatterns,
                Map.copyOf(immutableEnrichmentByEntityId));
    }

    private SearchEntitiesRequest allEntitiesRequest() {
        return SearchEntitiesRequest.newBuilder()
                .setQuery("")
                .setLimit(Integer.MAX_VALUE)
                .setContext(RequestContext.getDefaultInstance())
                .build();
    }

    private static final int CANONICAL_BODY_SAFE_MIN_LENGTH = 5;

    /**
     * Entry point for the three catalog-identity strings (canonical name, deprecated name, entity
     * id). Differs from {@link #addAliasPattern} in how it handles missing enrichment: when no
     * technology_alias row matches this canonical text, we apply a structural default driven by
     * length rather than silently adding to the body trie. Short canonicals (<5 chars) like "Make"
     * / "Text" / "COM" / "With" are common-English-word- shaped and default to title_heading_only
     * until the enrichment pipeline (or a manual edit) produces a positive signal.
     */
    private void addCanonicalPattern(
            Map<String, List<EntityCandidate>> patterns,
            Map<String, List<EntityCandidate>> bodyPatterns,
            Map<String, List<EntityCandidate>> titleHeadingPatterns,
            String value,
            Entity entity,
            AliasEnrichment enrichment) {
        if (enrichment != null || !properties.aliasGovernanceEnabled()) {
            addAliasPattern(
                    patterns, bodyPatterns, titleHeadingPatterns, value, entity, enrichment);
            return;
        }
        String normalized = normalize(value);
        if (normalized.length() < properties.acMinTermChars()) {
            return;
        }
        if (isSentinelPattern(entity.getId(), normalized)) {
            return;
        }
        EntityCandidate candidate =
                entityCandidate(
                        entity,
                        0.0f,
                        "canonical",
                        normalized.length() < CANONICAL_BODY_SAFE_MIN_LENGTH
                                ? TITLE_HEADING_ONLY
                                : BODY_ALLOWED);
        if (normalized.length() < CANONICAL_BODY_SAFE_MIN_LENGTH) {
            addCandidate(patterns, normalized, candidate);
            addCandidate(titleHeadingPatterns, normalized, candidate);
            return;
        }
        addCandidate(patterns, normalized, candidate);
        addCandidate(bodyPatterns, normalized, candidate);
        addCandidate(titleHeadingPatterns, normalized, candidate);
    }

    private void addAliasPattern(
            Map<String, List<EntityCandidate>> patterns,
            Map<String, List<EntityCandidate>> bodyPatterns,
            Map<String, List<EntityCandidate>> titleHeadingPatterns,
            String value,
            Entity entity,
            AliasEnrichment enrichment) {
        String normalized = normalize(value);
        if (normalized.length() < properties.acMinTermChars()) {
            return;
        }
        if (isSentinelPattern(entity.getId(), normalized)) {
            return;
        }

        String matchPolicy =
                enrichment == null || enrichment.getMatchPolicy().isBlank()
                        ? BODY_ALLOWED
                        : enrichment.getMatchPolicy();
        boolean surfaceable = enrichment == null || enrichment.getSurfaceable();
        if (!surfaceable) {
            return;
        }
        EntityCandidate candidate =
                entityCandidate(
                        entity,
                        enrichment == null ? 0.0f : enrichment.getAmbiguityScore(),
                        enrichment == null || enrichment.getAliasKind().isBlank()
                                ? "unknown"
                                : enrichment.getAliasKind(),
                        matchPolicy);

        if (!properties.aliasGovernanceEnabled()) {
            addCandidate(patterns, normalized, candidate);
            addCandidate(bodyPatterns, normalized, candidate);
            addCandidate(titleHeadingPatterns, normalized, candidate);
            return;
        }

        if (BODY_ALLOWED.equals(matchPolicy)) {
            addCandidate(patterns, normalized, candidate);
            addCandidate(bodyPatterns, normalized, candidate);
            addCandidate(titleHeadingPatterns, normalized, candidate);
            return;
        }

        if (TITLE_HEADING_ONLY.equals(matchPolicy)) {
            addCandidate(patterns, normalized, candidate);
            addCandidate(titleHeadingPatterns, normalized, candidate);
        }
    }

    private static void addCandidate(
            Map<String, List<EntityCandidate>> patterns,
            String normalized,
            EntityCandidate candidate) {
        List<EntityCandidate> candidates =
                patterns.computeIfAbsent(normalized, ignored -> new ArrayList<>());
        for (EntityCandidate existing : candidates) {
            if (existing.entityId().equals(candidate.entityId())) {
                return;
            }
        }
        candidates.add(candidate);
    }

    private static EntityCandidate entityCandidate(
            Entity entity, float ambiguityScore, String aliasKind, String matchPolicy) {
        return new EntityCandidate(
                entity.getId(),
                ambiguityScore,
                aliasKind,
                matchPolicy,
                entity.getEntityType(),
                entity.getTechRelevanceScore());
    }

    private static Map<String, List<EntityCandidate>> orderedCandidatesByPattern(
            Map<String, List<EntityCandidate>> patterns) {
        Map<String, List<EntityCandidate>> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, List<EntityCandidate>> entry : patterns.entrySet()) {
            List<EntityCandidate> candidates = new ArrayList<>(entry.getValue());
            candidates.sort(java.util.Comparator.comparing(EntityCandidate::ambiguityScore));
            ordered.put(entry.getKey(), List.copyOf(candidates));
        }
        return Collections.unmodifiableMap(ordered);
    }

    private static Map<String, List<String>> patternToEntityIds(
            Map<String, List<EntityCandidate>> candidatesByPattern) {
        Map<String, List<String>> patternToEntityIds = new LinkedHashMap<>();
        for (Map.Entry<String, List<EntityCandidate>> entry : candidatesByPattern.entrySet()) {
            patternToEntityIds.put(
                    entry.getKey(),
                    entry.getValue().stream().map(EntityCandidate::entityId).toList());
        }
        return Collections.unmodifiableMap(patternToEntityIds);
    }

    private static Map<String, String> patternToEntityId(
            Map<String, List<String>> patternToEntityIds) {
        Map<String, String> patternToEntityId = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : patternToEntityIds.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                patternToEntityId.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return Collections.unmodifiableMap(patternToEntityId);
    }

    private static Trie buildTrie(Map<String, ?> patterns) {
        Trie.TrieBuilder builder = Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps();
        patterns.keySet().forEach(builder::addKeyword);
        return builder.build();
    }

    private static Trie emptyTrie() {
        return Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps().build();
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private boolean isSentinelPattern(String entityId, String normalized) {
        return SentinelEntities.NO_ENTITY_ID.equals(entityId)
                || SentinelEntities.UNKNOWN_TECH_ENTITY_ID.equals(entityId)
                || SentinelEntities.NO_ENTITY_ID.equals(normalized)
                || SentinelEntities.UNKNOWN_TECH_ENTITY_ID.equals(normalized);
    }

    public record EntityCandidate(
            String entityId,
            float ambiguityScore,
            String aliasKind,
            String matchPolicy,
            String entityType,
            float techRelevanceScore) {}

    private record DictionarySnapshot(
            Trie bodyTrie,
            Trie titleHeadingTrie,
            Map<String, String> patternToEntityId,
            Map<String, List<String>> patternToEntityIds,
            Map<String, List<EntityCandidate>> aliasCandidatesByPattern,
            Map<String, List<AliasEnrichment>> enrichmentByEntityId) {}

    private record AliasKey(String entityId, String aliasText) {}
}
