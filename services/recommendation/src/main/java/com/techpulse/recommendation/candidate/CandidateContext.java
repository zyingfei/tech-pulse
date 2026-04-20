package com.techpulse.recommendation.candidate;

import java.util.List;

/**
 * Immutable input bag passed to every {@link CandidateProvider}.
 *
 * @param query text query from the caller, may be blank
 * @param seedEntityIds entity IDs the caller wants to use as graph-traversal seeds
 * @param limitHint soft upper bound per-provider; providers may exceed it slightly
 */
public record CandidateContext(String query, List<String> seedEntityIds, int limitHint) {

    public CandidateContext {
        query = query == null ? "" : query;
        seedEntityIds = seedEntityIds == null ? List.of() : List.copyOf(seedEntityIds);
        limitHint = limitHint <= 0 ? 20 : limitHint;
    }
}
