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
            Pattern.compile(
                    "[a-z0-9+#][a-z0-9+#.\\-]*[a-z0-9+#]|[a-z0-9+#]", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOWER_CASE_WORD = Pattern.compile("[a-z]+");
    private static final Pattern ASKS_ORIGIN =
            Pattern.compile(
                    "\\b(?:who|whose|created?|creators?|made|makers?|founded|founders?|invented"
                            + "|inventors?|designed|designers?|developers?|authors?|wrote|owns?"
                            + "|owners?|behind|maintainers?|maintains|origins?|original|history"
                            + "|come from|came from)\\b",
                    Pattern.CASE_INSENSITIVE);
    private static final String MARKER =
            "(?:alternatives?|replacements?|substitutes?|competitors?|rivals?|equivalents?)";
    // "Foo open source alternative": the adjectives belong to the wish, not to the name.
    private static final String QUALIFIERS =
            "(?:(?:an?|the|some|any|free|open[- ]?source|oss|self[- ]?host(?:ed|able)?|lighter"
                    + "|lightweight|cheaper|simpler|easier|faster|better|modern|newer|local|good"
                    + "|best|drop[- ]?in)\\s+)*";
    private static final Pattern NAMED_FIRST =
            Pattern.compile(
                    "^(?<name>.+?)\\s+" + QUALIFIERS + MARKER + "\\b(?<rest>.*)$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern NAMED_LAST =
            Pattern.compile(
                    "^(?<rest>.*?)\\b" + MARKER + "\\s+(?:to|for|of)\\s+(?<name>.+)$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern COMPARED =
            Pattern.compile(
                    "^(?<rest>.*?)\\b(?:instead of|similar to|other than|better than|rather than"
                            + "|like|beyond|(?:switch(?:ing)?|migrat(?:e|ing)|mov(?:e|ing))"
                            + " (?:away )?from|replac(?:e|ing)|compatible with)\\s+(?<name>.+)$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern VERSUS =
            Pattern.compile(
                    "^(?<name>.+?)\\s+(?:vs\\.?|versus|or (?:something|anything))\\b(?<rest>.*)$",
                    Pattern.CASE_INSENSITIVE);
    // "Foo alternative for batch jobs" names Foo; "alternative for Foo" has nothing before it.
    private static final Pattern PURPOSE =
            Pattern.compile(MARKER + "\\s+for\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING_QUALIFIERS =
            Pattern.compile("^" + QUALIFIERS, Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_QUALIFIERS =
            Pattern.compile("\\b" + QUALIFIERS + "$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_FILLER =
            Pattern.compile(
                    "\\b(?:an?|the|something|anything|some|but|and)\\s*$",
                    Pattern.CASE_INSENSITIVE);
    private static final int MAX_NAME_TOKENS = 5;

    /** Single words that are also product names or aliases, but not in a sentence like these. */
    private static final Set<String> NOT_A_NAME =
            Set.of(
                    ("is are was it its in on of to and but not my our ms after before with what"
                                    + " which can new old small big zero one two open source self"
                                    + " hosted free something thing an a the alternative for vs"
                                    + " local other better web build data time cloud server tools"
                                    + " tool app apps code")
                            .split(" "));

    /** A phrase that may name the product to replace, and what else the query asks for. */
    record Alternative(String name, String rest) {
        /** Longer names first, then names next to the marker. Only one pattern applies. */
        static List<Alternative> parse(String query) {
            String text = query.trim();
            Matcher first = NAMED_FIRST.matcher(text);
            Matcher last = NAMED_LAST.matcher(text);
            Matcher compared = COMPARED.matcher(text);
            Matcher versus = VERSUS.matcher(text);
            boolean named = first.matches();
            if (named && PURPOSE.matcher(text).find() && !onlyQualifiers(first.group("name"))) {
                return read(first, false);
            }
            if (last.matches()) return read(last, true);
            if (named) return read(first, false);
            if (compared.matches()) return read(compared, true);
            return versus.matches() ? read(versus, false) : List.of();
        }

        private static boolean onlyQualifiers(String text) {
            return LEADING_QUALIFIERS.matcher(text + " ").replaceFirst("").isBlank();
        }

        private static List<Alternative> read(Matcher m, boolean nameFollows) {
            List<Alternative> out = new ArrayList<>();
            List<String> words =
                    tokens(
                            TRAILING_QUALIFIERS
                                    .matcher(m.group("name").strip() + " ")
                                    .replaceFirst(""));
            if (words.isEmpty()) words = tokens(m.group("name"));
            int n = words.size();
            for (int length = Math.min(MAX_NAME_TOKENS, n); length > 0; length--) {
                for (int offset = 0; offset + length <= n; offset++) {
                    int from = nameFollows ? offset : n - length - offset;
                    List<String> name = words.subList(from, from + length);
                    if (length == 1
                            && (name.getFirst().length() < 2
                                    || NOT_A_NAME.contains(name.getFirst()))) continue;
                    List<String> left = new ArrayList<>();
                    if (nameFollows) {
                        left.addAll(words.subList(0, from));
                        left.addAll(words.subList(from + length, n));
                    }
                    String rest = (m.group("rest").strip() + " " + join(left)).strip();
                    out.add(
                            new Alternative(
                                    join(name),
                                    TRAILING_FILLER.matcher(rest).replaceFirst("").strip()));
                }
            }
            return out;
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

        List<Alternative> readings = Alternative.parse(query);
        Anchor replaced = resolve(readings);
        Entity anchor = replaced == null ? null : replaced.entity();
        float[] anchorVector = anchor == null ? null : storedVector(anchor.getId());

        Map<String, Double> toQuery = new LinkedHashMap<>(nearest(embedded.embedding()));
        Map<String, Double> toAnchor = anchorVector == null ? Map.of() : nearest(anchorVector);
        fill(toQuery, toAnchor.keySet(), embedded.embedding());
        Map<String, Double> anchorScores = new HashMap<>(toAnchor);
        if (anchorVector != null) fill(anchorScores, toQuery.keySet(), anchorVector);

        Set<String> unknown = anchor == null ? productWords(readings) : Set.of();
        List<Entity> pool =
                repository.batchGetEntities(List.copyOf(toQuery.keySet())).stream()
                        .filter(e -> anchor == null || !sameProduct(e, anchor))
                        .filter(e -> !isAddOn(e, unknown))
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
                anchor == null ? query : ask(replaced));
    }

    /** Says what the product is, for a reader that may not know the name. */
    private static String ask(Anchor replaced) {
        Entity entity = replaced.entity();
        String what =
                entity.getDescription().isBlank()
                        ? entity.getCanonicalName()
                        : entity.getCanonicalName() + " (" + entity.getDescription().strip() + ")";
        return ("alternative to " + what + " " + replaced.rest()).strip();
    }

    private record Anchor(Entity entity, String rest) {}

    private Anchor resolve(List<Alternative> readings) {
        for (Alternative reading : readings) {
            Entity entity =
                    repository
                            .resolveAlias(reading.name())
                            .flatMap(repository::getEntity)
                            .orElse(null);
            if (entity != null) return new Anchor(entity, reading.rest());
        }
        return null;
    }

    /** What is left of a product name that the catalog does not have. */
    private static Set<String> productWords(List<Alternative> readings) {
        if (readings.isEmpty()) return Set.of();
        return tokens(readings.getFirst().name()).stream()
                .filter(w -> w.length() > 3 && !NOT_A_NAME.contains(w))
                .collect(Collectors.toSet());
    }

    /** With "Foo" missing, "foo-client" matches "Foo alternatives" best, yet replaces nothing. */
    private static boolean isAddOn(Entity entity, Set<String> productWords) {
        String name =
                entity.getCanonicalName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9+#]", "");
        return productWords.stream().anyMatch(w -> name.contains(w) && !name.equals(w));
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

    /**
     * "Docker who created it" is about Docker: longest names first, each word used once.
     *
     * <p>"Source" in "open source", or "processing" in "job processing", is an ordinary word as far
     * as anyone can tell, so one lower-case word counts only in a question about origin.
     */
    static Set<String> mentions(String query, List<Entity> pool) {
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
        List<String> typed = TOKEN.matcher(query).results().map(r -> r.group()).toList();
        List<String> words = tokens(query);
        boolean asksOrigin = ASKS_ORIGIN.matcher(query).find();
        boolean[] used = new boolean[words.size()];
        Set<String> out = new HashSet<>();
        for (int n = Math.min(MAX_MENTION_TOKENS, words.size()); n > 0; n--) {
            for (int i = 0; i + n <= words.size(); i++) {
                if (IntStream.range(i, i + n).anyMatch(k -> used[k])) continue;
                if (n == 1 && words.get(i).length() == 1) continue;
                Entity entity = byName.get(join(words.subList(i, i + n)));
                if (entity == null) continue;
                IntStream.range(i, i + n).forEach(k -> used[k] = true);
                if (n == 1 && !asksOrigin && LOWER_CASE_WORD.matcher(typed.get(i)).matches())
                    continue;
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
