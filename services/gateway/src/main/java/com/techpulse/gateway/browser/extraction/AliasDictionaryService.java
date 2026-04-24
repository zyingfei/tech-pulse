package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.GetAliasEnrichmentRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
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
import org.ahocorasick.trie.Trie;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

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
            new DictionarySnapshot(emptyTrie(), emptyTrie(), Map.of(), Map.of());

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

    public Map<String, String> patternToEntityId() {
        return snapshot.patternToEntityId();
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
                    snapshot.patternToEntityId().size(),
                    properties.aliasGovernanceEnabled());
        } catch (Exception e) {
            log.warn("browser alias dictionary refresh failed: {}", e.getMessage());
        }
    }

    private DictionarySnapshot buildSnapshot() {
        CatalogServiceGrpc.CatalogServiceBlockingStub catalogStub = grpcClients.getCatalogServiceStub();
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

        Map<String, String> patterns = new LinkedHashMap<>();
        Map<String, String> bodyPatterns = new LinkedHashMap<>();
        Map<String, String> titleHeadingPatterns = new LinkedHashMap<>();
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
                    entity.getId(),
                    enrichmentByAlias.get(
                            new AliasKey(entity.getId(), normalize(entity.getCanonicalName()))));
            addCanonicalPattern(
                    patterns,
                    bodyPatterns,
                    titleHeadingPatterns,
                    entity.getName(),
                    entity.getId(),
                    enrichmentByAlias.get(
                            new AliasKey(entity.getId(), normalize(entity.getName()))));
            addCanonicalPattern(
                    patterns,
                    bodyPatterns,
                    titleHeadingPatterns,
                    entity.getId(),
                    entity.getId(),
                    enrichmentByAlias.get(
                            new AliasKey(entity.getId(), normalize(entity.getId()))));
            for (String alias : entity.getAliasesList()) {
                addAliasPattern(
                        patterns,
                        bodyPatterns,
                        titleHeadingPatterns,
                        alias,
                        entity.getId(),
                        enrichmentByAlias.get(new AliasKey(entity.getId(), normalize(alias))));
            }
        }
        return new DictionarySnapshot(
                buildTrie(bodyPatterns),
                buildTrie(titleHeadingPatterns),
                Map.copyOf(patterns),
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
     * Entry point for the three catalog-identity strings (canonical name,
     * deprecated name, entity id). Differs from {@link #addAliasPattern} in
     * how it handles missing enrichment: when no technology_alias row matches
     * this canonical text, we apply a structural default driven by length
     * rather than silently adding to the body trie. Short canonicals (<5
     * chars) like "Make" / "Text" / "COM" / "With" are common-English-word-
     * shaped and default to title_heading_only until the enrichment pipeline
     * (or a manual edit) produces a positive signal.
     */
    private void addCanonicalPattern(
            Map<String, String> patterns,
            Map<String, String> bodyPatterns,
            Map<String, String> titleHeadingPatterns,
            String value,
            String entityId,
            AliasEnrichment enrichment) {
        if (enrichment != null || !properties.aliasGovernanceEnabled()) {
            addAliasPattern(patterns, bodyPatterns, titleHeadingPatterns, value, entityId, enrichment);
            return;
        }
        String normalized = normalize(value);
        if (normalized.length() < properties.acMinTermChars()) {
            return;
        }
        if (normalized.length() < CANONICAL_BODY_SAFE_MIN_LENGTH) {
            patterns.putIfAbsent(normalized, entityId);
            titleHeadingPatterns.putIfAbsent(normalized, entityId);
            return;
        }
        patterns.putIfAbsent(normalized, entityId);
        bodyPatterns.putIfAbsent(normalized, entityId);
        titleHeadingPatterns.putIfAbsent(normalized, entityId);
    }

    private void addAliasPattern(
            Map<String, String> patterns,
            Map<String, String> bodyPatterns,
            Map<String, String> titleHeadingPatterns,
            String value,
            String entityId,
            AliasEnrichment enrichment) {
        String normalized = normalize(value);
        if (normalized.length() < properties.acMinTermChars()) {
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

        if (!properties.aliasGovernanceEnabled()) {
            patterns.putIfAbsent(normalized, entityId);
            bodyPatterns.putIfAbsent(normalized, entityId);
            titleHeadingPatterns.putIfAbsent(normalized, entityId);
            return;
        }

        if (BODY_ALLOWED.equals(matchPolicy)) {
            patterns.putIfAbsent(normalized, entityId);
            bodyPatterns.putIfAbsent(normalized, entityId);
            titleHeadingPatterns.putIfAbsent(normalized, entityId);
            return;
        }

        if (TITLE_HEADING_ONLY.equals(matchPolicy)) {
            patterns.putIfAbsent(normalized, entityId);
            titleHeadingPatterns.putIfAbsent(normalized, entityId);
        }
    }

    private static Trie buildTrie(Map<String, String> patterns) {
        Trie.TrieBuilder builder = Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps();
        patterns.keySet().forEach(builder::addKeyword);
        return builder.build();
    }

    private static Trie emptyTrie() {
        return Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps().build();
    }

    private String normalize(String value) {
        return value == null
                ? ""
                : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private record DictionarySnapshot(
            Trie bodyTrie,
            Trie titleHeadingTrie,
            Map<String, String> patternToEntityId,
            Map<String, List<AliasEnrichment>> enrichmentByEntityId) {}

    private record AliasKey(String entityId, String aliasText) {}
}
