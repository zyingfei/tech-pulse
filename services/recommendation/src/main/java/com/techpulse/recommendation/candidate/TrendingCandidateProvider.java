package com.techpulse.recommendation.candidate;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Selects top-trending technologies ordered by composite trend score.
 *
 * <p>Reads from {@code trend_summary} and {@code technology} — no graph traversal involved. This
 * provider always returns results even when no seed entities are given.
 *
 * <p>Surface-aware: for {@code trending_now}, weights favor breakout (short-window novelty). For
 * {@code discover} and other surfaces, uses a balanced composite score.
 */
@Component
public class TrendingCandidateProvider implements CandidateProvider {

    private final JdbcTemplate jdbcTemplate;

    public TrendingCandidateProvider(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String name() {
        return "trending";
    }

    @Override
    public List<String> generateCandidates(CandidateContext context) {
        int limit = Math.max(context.limitHint() * 2, 40);
        String surface = context.surface();

        // trending_now surface: heavier breakout weight for novelty/recency.
        // Other surfaces: balanced composite favoring sustained growth.
        String orderClause;
        if ("trending_now".equals(surface)) {
            orderClause =
                    """
                    COALESCE(ts.breakout_score, 0.0) * 0.50
                    + COALESCE(ts.growth_score,   0.0) * 0.30
                    + COALESCE(ts.momentum_score, 0.0) * 0.20 DESC,
                    t.id ASC
                    """;
        } else {
            orderClause =
                    """
                    COALESCE(ts.breakout_score, 0.0) * 0.4
                    + COALESCE(ts.growth_score,   0.0) * 0.35
                    + COALESCE(ts.momentum_score, 0.0) * 0.25 DESC,
                    t.id ASC
                    """;
        }

        return jdbcTemplate.queryForList(
                """
        SELECT t.id
        FROM technology t
        LEFT JOIN trend_summary ts ON ts.tech_id = t.id
        ORDER BY
        """
                        + orderClause
                        + """
        LIMIT ?
        """,
                String.class,
                limit);
    }
}
