package com.techpulse.gateway.browser.ranking;

import java.util.List;

public record RankedCandidates(String ranker, List<RankedCandidate> candidates) {
    public RankedCandidates {
        candidates = List.copyOf(candidates == null ? List.of() : candidates);
    }

    public record RankedCandidate(String id, String label, double score, int rank) {}
}
