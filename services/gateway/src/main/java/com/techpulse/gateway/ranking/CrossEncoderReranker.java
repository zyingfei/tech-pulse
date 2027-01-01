package com.techpulse.gateway.ranking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Optional second stage. Candidate IDs and first-stage scores never leave the gateway. */
@Component
public class CrossEncoderReranker {
    private static final Logger log = LoggerFactory.getLogger(CrossEncoderReranker.class);
    public static final int WINDOW = 50;
    private static final int MAX_TEXT = 256;
    private static final int MAX_QUERY = 512;
    // Chosen on draft-graded development queries; see data/eval/20270101-0700/README.md.
    private static final double BLEND_WEIGHT = 0.3;
    private final URI endpoint;
    private final Duration timeout;
    private final ObjectMapper mapper;
    private final HttpClient client;

    public CrossEncoderReranker(
            @Value("${techpulse.reranker.url:}") String url,
            @Value("${techpulse.reranker.timeout-ms:1500}") int timeoutMs,
            ObjectMapper mapper) {
        endpoint = url.isBlank() ? null : URI.create(url);
        timeout = Duration.ofMillis(timeoutMs);
        this.mapper = mapper;
        client = endpoint == null ? null : HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public boolean eligible(String query, int limit) {
        return endpoint != null
                && query != null
                && !query.isBlank()
                && query.length() <= MAX_QUERY
                && limit > 0
                && limit <= WINDOW;
    }

    public record Hit<T>(T item, Double score) {}

    private record Batch(String query, List<String> names) {}

    /** "name: description", cut to what the service accepts. A bare name says too little. */
    public static String describe(String name, String description) {
        String text =
                description == null || description.isBlank() ? name : name + ": " + description;
        return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT);
    }

    /** Orders by the model alone. */
    public <T> List<Hit<T>> top(
            String query, List<T> candidates, Function<T, String> name, int limit) {
        return top(query, candidates, name, null, limit);
    }

    /**
     * Adds the model's opinion to the first-stage score instead of replacing it: the model knows
     * what a text is about, the first stage knows popularity and what the product replaces. Logits
     * are standardized per query because their scale differs between queries.
     */
    public <T> List<Hit<T>> blend(
            String query,
            List<T> candidates,
            Function<T, String> text,
            ToDoubleFunction<T> firstStage,
            int limit) {
        return top(query, candidates, text, firstStage, limit);
    }

    private <T> List<Hit<T>> top(
            String query,
            List<T> candidates,
            Function<T, String> name,
            ToDoubleFunction<T> firstStage,
            int limit) {
        if (!eligible(query, limit) || candidates.size() < 2 || candidates.size() > WINDOW) {
            return original(candidates, limit);
        }
        List<String> names = candidates.stream().map(name).toList();
        if (names.stream().anyMatch(n -> n == null || n.isBlank() || n.length() > MAX_TEXT)) {
            return original(candidates, limit);
        }
        try {
            JsonNode scores = score(new Batch(query, names));
            if (!scores.isArray() || scores.size() != candidates.size()) {
                throw new IOException("Wrong score count");
            }
            List<Hit<T>> ranked = new ArrayList<>(candidates.size());
            for (int i = 0; i < scores.size(); i++) {
                JsonNode score = scores.get(i);
                if (!score.isNumber() || !Double.isFinite(score.doubleValue())) {
                    throw new IOException("Invalid score");
                }
                ranked.add(new Hit<>(candidates.get(i), score.doubleValue()));
            }
            // Stable sort preserves the first-stage tie break.
            ranked.sort(Comparator.comparingDouble(order(ranked, firstStage)).reversed());
            return ranked.subList(0, Math.min(limit, ranked.size()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalArgumentException ex) {
            log.debug("Reranker unavailable ({})", ex.getClass().getSimpleName());
        }
        return original(candidates, limit);
    }

    private static <T> ToDoubleFunction<Hit<T>> order(
            List<Hit<T>> hits, ToDoubleFunction<T> firstStage) {
        if (firstStage == null) return Hit::score;
        double mean = hits.stream().mapToDouble(Hit::score).average().orElse(0);
        double variance =
                hits.stream().mapToDouble(h -> Math.pow(h.score() - mean, 2)).average().orElse(0);
        double scale = BLEND_WEIGHT / (Math.sqrt(variance) + 1e-6);
        return h -> firstStage.applyAsDouble(h.item()) + scale * (h.score() - mean);
    }

    private static <T> List<Hit<T>> original(List<T> candidates, int limit) {
        return candidates.stream()
                .limit(Math.max(0, limit))
                .map(item -> new Hit<>(item, null))
                .toList();
    }

    private JsonNode score(Batch batch) throws IOException, InterruptedException {
        HttpRequest request =
                HttpRequest.newBuilder(endpoint)
                        .version(HttpClient.Version.HTTP_1_1)
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofByteArray(
                                        mapper.writeValueAsBytes(batch)))
                        .build();
        HttpResponse<byte[]> response =
                client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("Reranker unavailable");
        return mapper.readTree(response.body()).path("scores");
    }
}
