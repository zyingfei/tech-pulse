package com.techpulse.recommendation.candidate;

import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Selects technologies that are adjacent to the seed entities in the tech graph.
 *
 * <p>Reads from {@code tech_adjacency}. Falls back to an empty list when no seeds are provided —
 * the caller must ensure at least one other provider is active.
 */
@Component
public class GraphNeighborCandidateProvider implements CandidateProvider {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public GraphNeighborCandidateProvider(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String name() {
        return "graph_neighbor";
    }

    @Override
    public List<String> generateCandidates(CandidateContext context) {
        List<String> seeds = context.seedEntityIds();
        if (seeds.isEmpty()) {
            return List.of();
        }

        MapSqlParameterSource params =
                new MapSqlParameterSource()
                        .addValue("seeds", seeds)
                        .addValue("limit", context.limitHint() * 3);

        // Collect both outbound and inbound neighbors, weighted by edge weight.
        // Inner-join against `technology` on the non-seed side so suppressed
        // phantom rows can't be surfaced as a neighbor.
        List<String> neighbors = new ArrayList<>();
        neighbors.addAll(
                jdbcTemplate.queryForList(
                        """
            SELECT ta.to_tech_id AS id
            FROM tech_adjacency ta
            JOIN technology t ON t.id = ta.to_tech_id
            WHERE ta.from_tech_id IN (:seeds)
              AND ta.to_tech_id NOT IN (:seeds)
              AND t.suppressed_at IS NULL
            ORDER BY ta.weight DESC
            LIMIT :limit
            """,
                        params,
                        String.class));
        neighbors.addAll(
                jdbcTemplate.queryForList(
                        """
            SELECT ta.from_tech_id AS id
            FROM tech_adjacency ta
            JOIN technology t ON t.id = ta.from_tech_id
            WHERE ta.to_tech_id IN (:seeds)
              AND ta.from_tech_id NOT IN (:seeds)
              AND t.suppressed_at IS NULL
            ORDER BY ta.weight DESC
            LIMIT :limit
            """,
                        params,
                        String.class));
        return neighbors;
    }
}
