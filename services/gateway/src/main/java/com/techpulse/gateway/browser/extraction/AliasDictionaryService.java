package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.LinkedHashMap;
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

    private final InternalGrpcClients grpcClients;
    private final BrowserFacadeProperties properties;
    private final ExecutorService loaderExecutor =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "browser-alias-dictionary-loader");
                        thread.setDaemon(true);
                        return thread;
                    });

    private volatile DictionarySnapshot snapshot = new DictionarySnapshot(null, Map.of());

    public AliasDictionaryService(
            InternalGrpcClients grpcClients, BrowserFacadeProperties properties) {
        this.grpcClients = grpcClients;
        this.properties = properties;
    }

    @PostConstruct
    void loadInitialDictionary() {
        loaderExecutor.submit(this::refreshDictionarySafely);
    }

    /**
     * The catalog protobuf surface has no dedicated "list all technologies" RPC. This loader
     * reuses {@code SearchEntities(query="")} because the current catalog service implementation
     * resolves that to the full unsuppressed catalog while still returning aliases on each entity.
     */
    @Scheduled(fixedDelayString = "${techpulse.browser.ac.dictionary-refresh-seconds:3600}000")
    void scheduledRefresh() {
        refreshDictionarySafely();
    }

    public Optional<Trie> currentTrie() {
        return Optional.ofNullable(snapshot.trie());
    }

    public Map<String, String> patternToEntityId() {
        return snapshot.patternToEntityId();
    }

    @PreDestroy
    void shutdown() {
        loaderExecutor.shutdownNow();
    }

    private void refreshDictionarySafely() {
        try {
            snapshot = buildSnapshot();
            log.info(
                    "browser alias dictionary refreshed with {} patterns",
                    snapshot.patternToEntityId().size());
        } catch (Exception e) {
            log.warn("browser alias dictionary refresh failed: {}", e.getMessage());
        }
    }

    private DictionarySnapshot buildSnapshot() {
        CatalogServiceGrpc.CatalogServiceBlockingStub catalogStub = grpcClients.getCatalogServiceStub();
        if (catalogStub == null) {
            throw new IllegalStateException("catalog service stub unavailable");
        }

        Map<String, String> patterns = new LinkedHashMap<>();
        for (SearchHit hit : catalogStub.searchEntities(allEntitiesRequest()).getResultsList()) {
            Entity entity = hit.getEntity();
            addPattern(patterns, entity.getCanonicalName(), entity.getId());
            addPattern(patterns, entity.getName(), entity.getId());
            addPattern(patterns, entity.getId(), entity.getId());
            for (String alias : entity.getAliasesList()) {
                addPattern(patterns, alias, entity.getId());
            }
        }

        Trie.TrieBuilder builder = Trie.builder().ignoreCase().onlyWholeWords().ignoreOverlaps();
        patterns.keySet().forEach(builder::addKeyword);
        return new DictionarySnapshot(builder.build(), Map.copyOf(patterns));
    }

    private SearchEntitiesRequest allEntitiesRequest() {
        return SearchEntitiesRequest.newBuilder()
                .setQuery("")
                .setLimit(Integer.MAX_VALUE)
                .setContext(RequestContext.getDefaultInstance())
                .build();
    }

    private void addPattern(Map<String, String> patterns, String value, String entityId) {
        String normalized = normalize(value);
        if (normalized.length() < properties.acMinTermChars()) {
            return;
        }
        patterns.putIfAbsent(normalized, entityId);
    }

    private String normalize(String value) {
        return value == null
                ? ""
                : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private record DictionarySnapshot(Trie trie, Map<String, String> patternToEntityId) {}
}
