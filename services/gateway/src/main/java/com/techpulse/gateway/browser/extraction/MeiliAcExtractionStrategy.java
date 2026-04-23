package com.techpulse.gateway.browser.extraction;

import com.meilisearch.sdk.Client;
import com.meilisearch.sdk.Index;
import com.meilisearch.sdk.SearchRequest;
import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.common.RequestContext;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.ahocorasick.trie.Emit;
import org.ahocorasick.trie.Trie;
import com.meilisearch.sdk.model.Searchable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component("meili_ac")
public class MeiliAcExtractionStrategy implements EntityExtractionStrategy {
    private static final Logger log = LoggerFactory.getLogger(MeiliAcExtractionStrategy.class);
    private static final List<String> SEARCH_ATTRIBUTES =
            List.of("name", "aliases", "description", "category");
    private static final Pattern SENTENCE_BOUNDARY_PATTERN = Pattern.compile("[.!?]\\s+");

    private final BrowserFacadeProperties properties;
    private final AliasDictionaryService dictionary;
    private final Client client;

    public MeiliAcExtractionStrategy(
            BrowserFacadeProperties properties, AliasDictionaryService dictionary, Client client) {
        this.properties = properties;
        this.dictionary = dictionary;
        this.client = client;
    }

    @Override
    public List<ExtractionCandidate> extract(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context) {
        Map<String, CandidateAccumulator> accumulators = new LinkedHashMap<>();
        queryMeilisearch(snapshot, accumulators);
        extractDictionaryMatches(snapshot, accumulators);
        return accumulators.values().stream()
                .map(
                        accumulator ->
                                new ExtractionCandidate(
                                        accumulator.entityId(),
                                        accumulator.score(),
                                        List.copyOf(accumulator.provenance())))
                .toList();
    }

    private void queryMeilisearch(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            Map<String, CandidateAccumulator> accumulators) {
        Index index = client.index(properties.meiliIndexName());
        for (MeiliSignal signal : meiliSignals(snapshot)) {
            try {
                Searchable result =
                        CompletableFuture.supplyAsync(
                                        () -> {
                                            try {
                                                return index.search(meiliRequest(signal.query()));
                                            } catch (Exception e) {
                                                throw new RuntimeException(e);
                                            }
                                        })
                                .get(properties.meiliTimeoutMs(), TimeUnit.MILLISECONDS);
                int rank = 0;
                for (Map<String, Object> hit : result.getHits()) {
                    String entityId = stringValue(hit, "id");
                    if (entityId.isBlank()) {
                        rank++;
                        continue;
                    }
                    double score = extractRankingScore(hit, rank);
                    accumulate(
                            accumulators,
                            entityId,
                            score,
                            List.of(new SignalSource(signal.kind(), score)));
                    rank++;
                }
            } catch (TimeoutException e) {
                log.warn(
                        "browser annotate meili lookup timed out after {}ms for {}",
                        properties.meiliTimeoutMs(),
                        signal.kind());
            } catch (Exception e) {
                log.warn("browser annotate meili lookup failed for {}: {}", signal.kind(), e.getMessage());
            }
        }
    }

    private void extractDictionaryMatches(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            Map<String, CandidateAccumulator> accumulators) {
        Optional<Trie> trie = dictionary.currentTrie();
        if (trie.isEmpty()) {
            return;
        }
        scanAcSignal(accumulators, trie.get(), "ac_title", snapshot.title(), 1.0d);
        scanAcSignal(accumulators, trie.get(), "ac_selection", snapshot.selectedText(), 1.0d);
        if (snapshot.headings() != null) {
            for (BrowserAnnotateRequest.PageHeading heading : snapshot.headings()) {
                scanAcSignal(accumulators, trie.get(), "ac_heading", heading.text(), 1.0d);
            }
        }
        scanBodyAcSignal(accumulators, trie.get(), "ac_body", snapshot.visibleText(), 0.3d);
    }

    private void scanAcSignal(
            Map<String, CandidateAccumulator> accumulators,
            Trie trie,
            String kind,
            String raw,
            double baseWeight) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Emit emit : trie.parseText(raw)) {
            String entityId =
                    dictionary
                            .patternToEntityId()
                            .get(normalizePattern(emit.getKeyword()));
            if (entityId != null && !entityId.isBlank()) {
                counts.merge(entityId, 1, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            double score = baseWeight * Math.log1p(entry.getValue());
            accumulate(
                    accumulators,
                    entry.getKey(),
                    score,
                    List.of(SignalSource.of(kind, score)));
        }
    }

    private void scanBodyAcSignal(
            Map<String, CandidateAccumulator> accumulators,
            Trie trie,
            String kind,
            String raw,
            double baseWeight) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        List<Integer> sentenceStarts = sentenceStarts(raw);
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Set<Integer>> sentenceIndicesByEntity = new LinkedHashMap<>();
        for (Emit emit : trie.parseText(raw)) {
            String entityId =
                    dictionary
                            .patternToEntityId()
                            .get(normalizePattern(emit.getKeyword()));
            if (entityId == null || entityId.isBlank()) {
                continue;
            }
            counts.merge(entityId, 1, Integer::sum);
            sentenceIndicesByEntity
                    .computeIfAbsent(entityId, unused -> new HashSet<>())
                    .add(sentenceIndex(sentenceStarts, emit.getStart()));
        }
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            int distinctSentenceCount =
                    sentenceIndicesByEntity.getOrDefault(entry.getKey(), Set.of()).size();
            double score = baseWeight * Math.log1p(entry.getValue());
            accumulate(
                    accumulators,
                    entry.getKey(),
                    score,
                    List.of(
                            SignalSource.withMentions(
                                    kind, score, entry.getValue(), distinctSentenceCount)));
        }
    }

    private List<MeiliSignal> meiliSignals(BrowserAnnotateRequest.PageSnapshot snapshot) {
        List<MeiliSignal> signals = new ArrayList<>();
        addSignal(signals, "meili_title", snapshot.title());
        addSignal(signals, "meili_selection", snapshot.selectedText());
        if (snapshot.headings() != null) {
            for (BrowserAnnotateRequest.PageHeading heading : snapshot.headings().stream().limit(3).toList()) {
                addSignal(signals, "meili_heading", heading.text());
            }
        }
        addSignal(signals, "meili_url", urlQuery(snapshot));
        if (snapshot.links() != null) {
            snapshot.links().stream()
                    .map(BrowserAnnotateRequest.PageLink::text)
                    .filter(text -> text != null && !text.isBlank())
                    .limit(3)
                    .forEach(text -> addSignal(signals, "meili_body", text));
        }
        return signals;
    }

    private void addSignal(List<MeiliSignal> signals, String kind, String value) {
        if (value == null) {
            return;
        }
        String normalized = value.replaceAll("\\s+", " ").trim();
        if (!normalized.isBlank()) {
            signals.add(new MeiliSignal(kind, normalized));
        }
    }

    private SearchRequest meiliRequest(String query) {
        SearchRequest request = new SearchRequest(query);
        request.setLimit(properties.meiliPerSignalLimit());
        request.setAttributesToSearchOn(SEARCH_ATTRIBUTES.toArray(String[]::new));
        request.setShowRankingScore(true);
        return request;
    }

    private double extractRankingScore(Map<String, Object> hit, int rank) {
        Object rankingScore = hit.get("_rankingScore");
        if (rankingScore instanceof Number number) {
            double raw = number.doubleValue();
            return raw > 1.0d ? raw / 1000.0d : raw;
        }
        return 1.0d / (1 + rank);
    }

    private String urlQuery(BrowserAnnotateRequest.PageSnapshot snapshot) {
        String raw = firstNonBlank(snapshot.canonicalUrl(), snapshot.url());
        if (raw.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(raw);
            String[] segments = uri.getPath().split("/");
            List<String> words = new ArrayList<>();
            for (String segment : segments) {
                String cleaned = segment.replaceAll("[^A-Za-z0-9]+", " ").trim();
                if (!cleaned.isBlank()) {
                    words.add(cleaned);
                }
            }
            return String.join(" ", words);
        } catch (Exception e) {
            return "";
        }
    }

    private void accumulate(
            Map<String, CandidateAccumulator> accumulators,
            String entityId,
            double score,
            List<SignalSource> provenance) {
        if (entityId == null || entityId.isBlank() || score <= 0.0d) {
            return;
        }
        accumulators.compute(
                entityId,
                (id, existing) -> {
                    if (existing == null) {
                        return new CandidateAccumulator(id, score, new ArrayList<>(provenance));
                    }
                    List<SignalSource> combined = new ArrayList<>(existing.provenance());
                    combined.addAll(provenance);
                    return new CandidateAccumulator(id, existing.score() + score, combined);
                });
    }

    private String stringValue(Map<String, Object> hit, String key) {
        Object value = hit.get(key);
        return value == null ? "" : value.toString().trim();
    }

    private String normalizePattern(String value) {
        return value == null
                ? ""
                : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second == null ? "" : second;
    }

    private List<Integer> sentenceStarts(String raw) {
        List<Integer> sentenceStarts = new ArrayList<>();
        sentenceStarts.add(0);
        Matcher matcher = SENTENCE_BOUNDARY_PATTERN.matcher(raw);
        while (matcher.find()) {
            sentenceStarts.add(matcher.end());
        }
        return sentenceStarts;
    }

    private int sentenceIndex(List<Integer> sentenceStarts, int offset) {
        int index = Collections.binarySearch(sentenceStarts, offset);
        if (index >= 0) {
            return index;
        }
        return Math.max(0, -index - 2);
    }

    private record MeiliSignal(String kind, String query) {}

    private record CandidateAccumulator(
            String entityId, double score, List<SignalSource> provenance) {}
}
