package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component("token_frequency")
public class TokenFrequencyExtractionStrategy implements EntityExtractionStrategy {
    private static final Logger log =
            LoggerFactory.getLogger(TokenFrequencyExtractionStrategy.class);
    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("[A-Za-z][A-Za-z0-9+#._/-]{1,39}");

    private final InternalGrpcClients grpcClients;
    private final BrowserFacadeProperties properties;

    public TokenFrequencyExtractionStrategy(
            InternalGrpcClients grpcClients, BrowserFacadeProperties properties) {
        this.grpcClients = grpcClients;
        this.properties = properties;
    }

    @Override
    public List<ExtractionCandidate> extract(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context) {
        Map<String, CandidateAccumulator> accumulators = new LinkedHashMap<>();

        for (SearchSignal signal : buildSearchSignals(snapshot)) {
            try {
                SearchEntitiesResponse response =
                        grpcClients
                                .getCatalogServiceStub()
                                .searchEntities(
                                        SearchEntitiesRequest.newBuilder()
                                                .setQuery(signal.query())
                                                .setLimit(properties.searchResultLimit())
                                                .setContext(context)
                                                .build());
                int rank = 0;
                for (SearchHit hit : response.getResultsList()) {
                    accumulate(accumulators, hit.getEntity().getId(), scoreSearchHit(hit, rank), List.of());
                    rank++;
                }
            } catch (Exception e) {
                log.warn(
                        "browser annotate search fallback failed for query '{}': {}",
                        signal.query(),
                        e.getMessage());
            }
        }

        for (Map.Entry<String, Double> entry : buildAliasCandidates(snapshot).entrySet()) {
            try {
                ResolveAliasResponse response =
                        grpcClients
                                .getCatalogServiceStub()
                                .resolveAlias(
                                        ResolveAliasRequest.newBuilder()
                                                .setAlias(entry.getKey())
                                                .setContext(context)
                                                .build());
                if (response.getFound() && !response.getCanonicalId().isBlank()) {
                    double score = entry.getValue();
                    accumulate(
                            accumulators,
                            response.getCanonicalId(),
                            score,
                            List.of(new SignalSource("token_frequency_alias", score)));
                }
            } catch (Exception e) {
                log.warn(
                        "browser annotate alias fallback failed for '{}': {}",
                        entry.getKey(),
                        e.getMessage());
            }
        }

        return accumulators.values().stream()
                .map(
                        accumulator ->
                                new ExtractionCandidate(
                                        accumulator.entityId(),
                                        accumulator.score(),
                                        List.copyOf(accumulator.provenance())))
                .toList();
    }

    private List<SearchSignal> buildSearchSignals(BrowserAnnotateRequest.PageSnapshot snapshot) {
        List<SearchSignal> signals = new ArrayList<>();
        addSearchSignal(signals, snapshot.selectedText());
        addSearchSignal(signals, snapshot.title());
        List<BrowserAnnotateRequest.PageHeading> headings =
                snapshot.headings() == null ? List.of() : snapshot.headings();
        for (BrowserAnnotateRequest.PageHeading heading : headings.stream().limit(3).toList()) {
            addSearchSignal(signals, heading.text());
        }
        addSearchSignal(signals, truncate(safe(snapshot.visibleText()), 240));
        return signals;
    }

    private void addSearchSignal(List<SearchSignal> signals, String raw) {
        String query = normalizeWhitespace(raw);
        if (!query.isBlank()) {
            signals.add(new SearchSignal(truncate(query, 120)));
        }
    }

    private LinkedHashMap<String, Double> buildAliasCandidates(
            BrowserAnnotateRequest.PageSnapshot snapshot) {
        LinkedHashMap<String, Double> candidates = new LinkedHashMap<>();
        addNgrams(candidates, snapshot.selectedText());
        addNgrams(candidates, snapshot.title());
        if (snapshot.headings() != null) {
            for (BrowserAnnotateRequest.PageHeading heading :
                    snapshot.headings().stream().limit(4).toList()) {
                addNgrams(candidates, heading.text());
            }
        }
        addVisibleTextTokens(candidates, snapshot.visibleText());

        LinkedHashMap<String, Double> limited = new LinkedHashMap<>();
        candidates.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(properties.aliasCandidateLimit())
                .forEach(entry -> limited.put(entry.getKey(), entry.getValue()));
        return limited;
    }

    private void addNgrams(LinkedHashMap<String, Double> candidates, String raw) {
        List<String> tokens = tokenize(raw);
        int limit = Math.min(tokens.size(), 12);
        for (int i = 0; i < limit; i++) {
            String token = normalizeCandidate(tokens.get(i));
            if (!isCandidateToken(token)) {
                continue;
            }
            candidates.merge(token, 1.0d, Double::sum);
            if (i + 1 < limit) {
                String bigram = normalizeCandidate(tokens.get(i) + " " + tokens.get(i + 1));
                if (isUsefulPhrase(bigram)) {
                    candidates.merge(bigram, 1.0d, Double::sum);
                }
            }
            if (i + 2 < limit) {
                String trigram =
                        normalizeCandidate(
                                tokens.get(i)
                                        + " "
                                        + tokens.get(i + 1)
                                        + " "
                                        + tokens.get(i + 2));
                if (isUsefulPhrase(trigram)) {
                    candidates.merge(trigram, 1.0d, Double::sum);
                }
            }
        }
    }

    private void addVisibleTextTokens(LinkedHashMap<String, Double> candidates, String visibleText) {
        String preview = truncate(safe(visibleText), properties.aliasPreviewChars());
        Map<String, Integer> counts = new HashMap<>();
        for (String token : tokenize(preview)) {
            String normalized = normalizeCandidate(token);
            if (!isCandidateToken(normalized)) {
                continue;
            }
            counts.merge(normalized, 1, Integer::sum);
        }

        counts.entrySet().stream()
                .sorted(
                        Map.Entry.<String, Integer>comparingByValue()
                                .reversed()
                                .thenComparing(Map.Entry::getKey))
                .limit(24)
                .forEach(entry -> candidates.merge(entry.getKey(), (double) entry.getValue(), Double::sum));
    }

    private List<String> tokenize(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN_PATTERN.matcher(raw);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private boolean isCandidateToken(String token) {
        return token.length() >= 2
                && token.length() <= 40
                && token.chars().anyMatch(Character::isLetter)
                && !token.chars().allMatch(Character::isDigit);
    }

    private boolean isUsefulPhrase(String phrase) {
        if (phrase.isBlank() || phrase.length() < 3) {
            return false;
        }
        return phrase.chars().anyMatch(Character::isLetter);
    }

    private double scoreSearchHit(SearchHit hit, int rank) {
        double composite =
                (0.6d * hit.getLexicalScore())
                        + (0.3d * hit.getSemanticScore())
                        + (0.1d * hit.getEntity().getQualityScore());
        return composite / (1.0d + rank);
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

    private String normalizeCandidate(String value) {
        return normalizeWhitespace(value).toLowerCase(Locale.ROOT);
    }

    private String normalizeWhitespace(String value) {
        return safe(value).replaceAll("\\s+", " ").trim();
    }

    private String truncate(String value, int maxChars) {
        return value.length() <= maxChars ? value : value.substring(0, maxChars);
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private record SearchSignal(String query) {}

    private record CandidateAccumulator(
            String entityId, double score, List<SignalSource> provenance) {}
}
