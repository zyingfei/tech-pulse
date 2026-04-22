package com.techpulse.recommendation.candidate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Selects top-trending technologies ordered by composite trend score.
 *
 * <p>Reads from {@code trend_summary} and {@code technology} — no graph traversal involved. This
 * provider always returns results even when no seed entities are given.
 *
 * <p>Surface-aware:
 *
 * <ul>
 *   <li>{@code trending_now} — requires {@code breakout_score > 0} and non-zero composite trend
 *       signal. <b>Never</b> falls back to quality ordering; if fewer than {@code limit} entities
 *       qualify the provider returns fewer items and surfaces a structured
 *       {@link #lastShortfall() shortfall} that the caller can attach to response metadata.
 *   <li>{@code discover} — requires {@code momentum_score > 0} and non-zero composite trend
 *       signal. May fall back to {@code quality_score DESC} when eligible candidates are short of
 *       the requested limit; fallback entity IDs are reported via {@link #lastQualityFallbackIds()}
 *       so the caller can mark them with a {@code reason_code='quality_fallback'} in the ranked
 *       protobuf response.
 *   <li>Other surfaces — same gate (sum(breakout,growth,momentum) &gt; 0), no additional
 *       per-surface requirement and no quality fallback.
 * </ul>
 */
@Component
public class TrendingCandidateProvider implements CandidateProvider {

    private static final Logger log = LoggerFactory.getLogger(TrendingCandidateProvider.class);

    private final JdbcTemplate jdbcTemplate;

    /**
     * Captures the last candidate-generation outcome so the caller can promote
     * it into {@link com.techpulse.proto.common.ResponseMetadata}. Held per-
     * instance because provider invocations are single-threaded inside a gRPC
     * request (each request gets a fresh orchestration path).
     *
     * <p>Thread-local for safety in case the same provider is invoked from
     * parallel requests (e.g. include_shadow paths that rank twice).
     */
    private final ThreadLocal<Outcome> lastOutcome =
            ThreadLocal.withInitial(() -> Outcome.EMPTY);

    public TrendingCandidateProvider(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String name() {
        return "trending";
    }

    @Override
    public List<String> generateCandidates(CandidateContext context) {
        Outcome outcome = generateDetailed(context);
        lastOutcome.set(outcome);
        return outcome.candidates();
    }

    /**
     * Returns the last outcome recorded by this thread's most recent call to
     * {@link #generateCandidates}. The caller (RecommendationServiceImpl) reads
     * this to attach shortfall metadata and quality-fallback reason codes.
     */
    public Outcome lastOutcome() {
        return lastOutcome.get();
    }

    /**
     * Runs the eligibility query and applies surface-aware gating, returning
     * candidates plus structured metadata.
     */
    public Outcome generateDetailed(CandidateContext context) {
        int requested = Math.max(context.limitHint() * 2, 40);
        String surface = context.surface();

        // Per-surface gate: which trend signal must be strictly > 0?
        // trending_now — breakout is the signal of recency/novelty.
        // discover     — momentum is the signal of sustained growth.
        // others       — only the composite > 0 requirement applies.
        String surfacePredicate;
        String orderClause;
        if ("trending_now".equals(surface)) {
            surfacePredicate = "AND COALESCE(ts.breakout_score, 0.0) > 0.0";
            orderClause =
                    """
                    COALESCE(ts.breakout_score, 0.0) * 0.50
                    + COALESCE(ts.growth_score,   0.0) * 0.30
                    + COALESCE(ts.momentum_score, 0.0) * 0.20 DESC,
                    t.id ASC
                    """;
        } else if ("discover".equals(surface)) {
            surfacePredicate = "AND COALESCE(ts.momentum_score, 0.0) > 0.0";
            orderClause =
                    """
                    COALESCE(ts.breakout_score, 0.0) * 0.4
                    + COALESCE(ts.growth_score,   0.0) * 0.35
                    + COALESCE(ts.momentum_score, 0.0) * 0.25 DESC,
                    t.id ASC
                    """;
        } else {
            surfacePredicate = "";
            orderClause =
                    """
                    COALESCE(ts.breakout_score, 0.0) * 0.4
                    + COALESCE(ts.growth_score,   0.0) * 0.35
                    + COALESCE(ts.momentum_score, 0.0) * 0.25 DESC,
                    t.id ASC
                    """;
        }

        // INNER JOIN (not LEFT JOIN) means entities without a trend_summary
        // row drop out entirely — prior LEFT JOIN was the root cause of the
        // alphabetical-junk Discover top-5 on no-seed queries.
        //
        // suppressed_at IS NULL filters out phantom entities (see A3 in
        // data-quality-v1). The column is added in V16; it defaults to NULL so
        // the clause is NULL-safe against older schemas for tests.
        String sql =
                """
                SELECT t.id
                FROM technology t
                INNER JOIN trend_summary ts ON ts.tech_id = t.id
                WHERE t.suppressed_at IS NULL
                  AND (COALESCE(ts.breakout_score, 0.0)
                     + COALESCE(ts.growth_score,   0.0)
                     + COALESCE(ts.momentum_score, 0.0)) > 0.0
                """
                        + surfacePredicate
                        + """

                ORDER BY
                """
                        + orderClause
                        + """

                LIMIT ?
                """;

        List<String> eligible = jdbcTemplate.queryForList(sql, String.class, requested);

        // trending_now: never fall back. Surface shortfall metadata so the
        // caller knows the returned list is intentionally short.
        if ("trending_now".equals(surface)) {
            if (eligible.size() < requested) {
                log.info(
                        "[trending] candidate_shortfall surface=trending_now actual={} requested={}",
                        eligible.size(),
                        requested);
                return new Outcome(
                        eligible,
                        Set.of(),
                        new Shortfall(eligible.size(), requested, "trending_now"));
            }
            return new Outcome(eligible, Set.of(), null);
        }

        // discover: may pad with quality_score DESC fallback, marked per-candidate.
        if ("discover".equals(surface) && eligible.size() < requested) {
            int deficit = requested - eligible.size();
            Set<String> alreadyHave = new LinkedHashSet<>(eligible);
            List<String> fallback =
                    jdbcTemplate.queryForList(
                            """
                            SELECT t.id
                            FROM technology t
                            WHERE t.suppressed_at IS NULL
                              AND (? = 0 OR t.id NOT IN ("""
                                    + placeholders(alreadyHave.size())
                                    + """
                                    ))
                            ORDER BY COALESCE(t.quality_score, 0.0) DESC, t.id ASC
                            LIMIT ?
                            """,
                            String.class,
                            mergeArgs(alreadyHave, deficit));
            List<String> merged = new ArrayList<>(eligible);
            Set<String> fallbackIds = new LinkedHashSet<>();
            for (String id : fallback) {
                if (!alreadyHave.contains(id)) {
                    merged.add(id);
                    fallbackIds.add(id);
                }
            }
            log.info(
                    "[trending] quality_fallback surface=discover eligible={} fallback={} requested={}",
                    eligible.size(),
                    fallbackIds.size(),
                    requested);
            return new Outcome(merged, Collections.unmodifiableSet(fallbackIds), null);
        }

        return new Outcome(eligible, Set.of(), null);
    }

    private static String placeholders(int n) {
        if (n <= 0) {
            // Produce a sentinel that the `? = 0 OR` short-circuits; keep the
            // IN () list syntactically valid even when empty.
            return "NULL";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append('?');
        }
        return sb.toString();
    }

    private static Object[] mergeArgs(Set<String> already, int deficit) {
        int n = already.size();
        // The SQL shape is: fill ? = 0 OR id NOT IN (p1, p2, ...) LIMIT ?
        // Args: [n, p1, p2, ..., deficit]
        Object[] args = new Object[n + 2];
        args[0] = n; // the `? = 0` guard so an empty `already` set degenerates cleanly
        int i = 1;
        for (String s : already) args[i++] = s;
        args[i] = deficit;
        return args;
    }

    /** Structured outcome returned from {@link #generateDetailed}. */
    public record Outcome(
            List<String> candidates, Set<String> qualityFallbackIds, Shortfall shortfall) {
        public static final Outcome EMPTY = new Outcome(List.of(), Set.of(), null);
    }

    /**
     * Candidate-count shortfall — only populated for surfaces that forbid
     * quality fallback (currently {@code trending_now}).
     */
    public record Shortfall(int actual, int requested, String surface) {}
}
