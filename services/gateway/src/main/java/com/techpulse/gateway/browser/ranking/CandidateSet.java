package com.techpulse.gateway.browser.ranking;

import java.util.List;

public record CandidateSet(List<Candidate> candidates) {
    public CandidateSet {
        candidates = List.copyOf(candidates == null ? List.of() : candidates);
    }

    public record Candidate(String id, String label, double score) {}
}
