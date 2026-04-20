package com.techpulse.recommendation.candidate;

import java.util.List;

/**
 * Produces a set of candidate entity IDs for ranking.
 *
 * <p>Each provider uses a different signal source (trending metrics, graph neighbors, etc.).
 * Multiple providers are combined and de-duplicated by the caller before ranking.
 */
public interface CandidateProvider {

    String name();

    /**
     * Returns candidate entity IDs.
     *
     * @param context carries the query text, seed entity IDs, and request limit hint
     */
    List<String> generateCandidates(CandidateContext context);
}
