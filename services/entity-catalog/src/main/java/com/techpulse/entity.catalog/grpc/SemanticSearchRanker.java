package com.techpulse.entity.catalog.grpc;

import com.techpulse.entity.catalog.embedding.TextEmbeddingService;
import com.techpulse.entity.catalog.repository.CatalogRepository;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.catalog.EntitySimilarity;
import com.techpulse.proto.catalog.SearchHit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Answers searches that describe a need ("Kafka alternative for streaming") instead of naming an
 * entity. Substring lookup cannot match those, because no name contains the whole sentence.
 *
 * <p>The product named in an "alternative" query is the thing to replace, so it anchors the search
 * and never appears in the results. Weights were chosen on the train split only; see
 * data/eval/20261231-2100/README.md.
 */
final class SemanticSearchRanker {
    static final int WINDOW = 50;
    private static final int RETRIEVE = 200;
    private static final double QUALITY_WEIGHT = 0.3;
    private static final double ANCHOR_WEIGHT = 0.5;
    private static final double MENTION_BOOST = 1.0;
    private static final float MENTION_MIN_QUALITY = 0.5f;
    private static final int MAX_MENTION_TOKENS = 4;
    // search_entities' score for "no lexical evidence"; keeps the gateway's exact-match rule
    // intact.
    private static final float NO_LEXICAL_MATCH = 0.3f;

    private static final Pattern TOKEN =
            Pattern.compile("[a-z0-9+#][a-z0-9+#.\\-]*[a-z0-9+#]|[a-z0-9+#]");
    private static final Pattern NAMED_FIRST =
            Pattern.compile(
                    "^(.+?)\\s+(?:alternatives?|replacements?|competitors?)\\b(.*)$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern NAMED_LAST =
            Pattern.compile(
                    "^(.*?)\\b(?:alternatives? to|replacements? for|instead of|similar to|like"
                            + "|beyond|competitors? (?:to|of))\\s+(.+)$",
                    Pattern.CASE_INSENSITIVE);

    /** Phrases that may name the product to replace, longest first, and the words around them. */
    record Alternative(List<String> phrases, String rest) {
        static Optional<Alternative> parse(String query) {
            Matcher first = NAMED_FIRST.matcher(query.trim());
            if (first.matches()) {
                List<String> words = tokens(first.group(1));
                return Optional.of(
                        new Alternative(
                                IntStream.range(0, words.size())
                                        .mapToObj(i -> join(words.subList(i, words.size())))
                                        .toList(),
                                first.group(2).trim()));
            }
            Matcher last = NAMED_LAST.matcher(query.trim());
            if (last.matches()) {
                List<String> words = tokens(last.group(2));
                return Optional.of(
                        new Alternative(
                                IntStream.range(0, words.size())
                                        .mapToObj(i -> join(words.subList(0, words.size() - i)))
                                        .toList(),
                                last.group(1).trim()));
            }
            return Optional.empty();
        }
    }

    /**
     * Hits carry the blended score in retrieval_score; rerankQuery is what a reranker should ask.
     */
    record Ranked(List<SearchHit> hits, String rerankQuery) {
        static final Ranked EMPTY = new Ranked(List.of(), "");
    }

    private final CatalogRepository repository;
    private final TextEmbeddingService embeddings;

    SemanticSearchRanker(CatalogRepository repository, TextEmbeddingService embeddings) {
        this.repository = repository;
        this.embeddings = embeddings;
    }

    Ranked search(String query) {
        TextEmbeddingService.EmbeddingResult embedded = embeddings.embed(query);
        if (embedded.degraded() || embedded.embedding().length == 0) return Ranked.EMPTY;

        Alternative alternative = Alternative.parse(query).orElse(null);
        Entity anchor = alternative == null ? null : resolve(alternative.phrases()).orElse(null);
        float[] anchorVector = anchor == null ? null : storedVector(anchor.getId());

        Map<String, Double> toQuery = new LinkedHashMap<>(nearest(embedded.embedding()));
        Map<String, Double> toAnchor = anchorVector == null ? Map.of() : nearest(anchorVector);
        fill(toQuery, toAnchor.keySet(), embedded.embedding());
        Map<String, Double> anchorScores = new HashMap<>(toAnchor);
        if (anchorVector != null) fill(anchorScores, toQuery.keySet(), anchorVector);

        List<Entity> pool =
                repository.batchGetEntities(List.copyOf(toQuery.keySet())).stream()
                        .filter(e -> anchor == null || !sameProduct(e, anchor))
                        .toList();
        Set<String> mentioned = anchor == null ? mentions(query, pool) : Set.of();

        List<SearchHit> hits = new ArrayList<>(pool.size());
        for (Entity entity : pool) {
            String id = entity.getId();
            double similarity = toQuery.getOrDefault(id, 0.0);
            double score =
                    similarity
                            + QUALITY_WEIGHT * entity.getQualityScore()
                            + ANCHOR_WEIGHT * anchorScores.getOrDefault(id, 0.0)
                            + (mentioned.contains(id) ? MENTION_BOOST : 0.0);
            hits.add(
                    SearchHit.newBuilder()
                            .setEntity(entity)
                            .setLexicalScore(NO_LEXICAL_MATCH)
                            .setSemanticScore((float) similarity)
                            .setRetrievalScore((float) score)
                            .build());
        }
        hits.sort(
                Comparator.comparingDouble(SearchHit::getRetrievalScore)
                        .reversed()
                        .thenComparing(hit -> hit.getEntity().getId()));
        return new Ranked(
                List.copyOf(hits.subList(0, Math.min(WINDOW, hits.size()))),
                anchor == null ? query : describe(anchor, alternative.rest()));
    }

    /** What the product does, not its name: a reranker scores relevance, not substitution. */
    private static String describe(Entity anchor, String rest) {
        String what =
                anchor.getDescription().isBlank()
                        ? anchor.getCanonicalName()
                        : anchor.getDescription().strip().replaceAll("\\.+$", "");
        return (what + " " + rest).trim();
    }

    private Optional<Entity> resolve(List<String> phrases) {
        return phrases.stream()
                .map(repository::resolveAlias)
                .flatMap(Optional::stream)
                .findFirst()
                .flatMap(repository::getEntity);
    }

    private static boolean sameProduct(Entity entity, Entity anchor) {
        return entity.getId().equals(anchor.getId())
                || entity.getCanonicalName().equalsIgnoreCase(anchor.getCanonicalName());
    }

    private Map<String, Double> nearest(float[] vector) {
        // -1 keeps every neighbour: the blend decides, not a similarity cut-off.
        return repository.nearestEntities(vector, RETRIEVE, -1f).stream()
                .collect(
                        Collectors.toMap(
                                EntitySimilarity::getEntityId,
                                s -> (double) s.getSimilarity(),
                                (a, b) -> a,
                                LinkedHashMap::new));
    }

    private float[] storedVector(String id) {
        return repository.batchGetEmbeddings(List.of(id)).stream()
                .findFirst()
                .map(SemanticSearchRanker::vector)
                .orElse(null);
    }

    /** Each neighbour list knows one similarity; compute the other from the stored vector. */
    private void fill(Map<String, Double> scores, Set<String> ids, float[] vector) {
        List<String> missing = ids.stream().filter(id -> !scores.containsKey(id)).toList();
        for (EntityEmbedding e : repository.batchGetEmbeddings(missing)) {
            scores.put(e.getId(), cosine(vector(e), vector));
        }
    }

    private static float[] vector(EntityEmbedding e) {
        float[] out = new float[e.getEmbeddingCount()];
        for (int i = 0; i < out.length; i++) out[i] = e.getEmbedding(i);
        return out;
    }

    private static double cosine(float[] a, float[] b) {
        if (a.length != b.length) return 0.0;
        double dot = 0, aa = 0, bb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            aa += a[i] * a[i];
            bb += b[i] * b[i];
        }
        return aa == 0 || bb == 0 ? 0.0 : Math.max(0.0, Math.min(1.0, dot / Math.sqrt(aa * bb)));
    }

    /** "Docker who created it" is about Docker: longest names first, each word used once. */
    private static Set<String> mentions(String query, List<Entity> pool) {
        Map<String, Entity> byName = new HashMap<>();
        for (Entity entity : pool) {
            List<String> names = new ArrayList<>(entity.getAliasesList());
            names.add(entity.getCanonicalName());
            for (String name : names) {
                byName.merge(
                        join(tokens(name)),
                        entity,
                        (a, b) -> b.getQualityScore() > a.getQualityScore() ? b : a);
            }
        }
        List<String> words = tokens(query);
        boolean[] used = new boolean[words.size()];
        Set<String> out = new HashSet<>();
        for (int n = Math.min(MAX_MENTION_TOKENS, words.size()); n > 0; n--) {
            for (int i = 0; i + n <= words.size(); i++) {
                if (IntStream.range(i, i + n).anyMatch(k -> used[k])) continue;
                if (n == 1 && words.get(i).length() == 1) continue;
                Entity entity = byName.get(join(words.subList(i, i + n)));
                if (entity == null) continue;
                IntStream.range(i, i + n).forEach(k -> used[k] = true);
                if (entity.getQualityScore() > MENTION_MIN_QUALITY) out.add(entity.getId());
            }
        }
        return out;
    }

    private static List<String> tokens(String text) {
        return TOKEN.matcher(text.toLowerCase(Locale.ROOT)).results().map(r -> r.group()).toList();
    }

    private static String join(List<String> words) {
        return String.join(" ", words);
    }
}
