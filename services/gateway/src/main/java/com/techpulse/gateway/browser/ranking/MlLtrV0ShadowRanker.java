package com.techpulse.gateway.browser.ranking;

import java.util.ArrayList;
import java.util.List;

public final class MlLtrV0ShadowRanker implements Ranker {
    public static final String ID = "ml_ltr_v0";

    private static final double MAX_NOISE = 0.001d;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public RankedCandidates rank(CandidateSet candidates, FeatureMap features) {
        List<RankedCandidates.RankedCandidate> ranked = new ArrayList<>();
        int rank = 1;
        for (CandidateSet.Candidate candidate : candidates.candidates()) {
            ranked.add(
                    new RankedCandidates.RankedCandidate(
                            candidate.id(),
                            candidate.label(),
                            boundedScore(candidate.score() + deterministicNoise(candidate.id())),
                            rank++));
        }
        return new RankedCandidates(id(), ranked);
    }

    private static double deterministicNoise(String id) {
        int bucket = Math.floorMod(id == null ? 0 : id.hashCode(), 1_001);
        return (bucket / 1_000.0d) * MAX_NOISE;
    }

    private static double boundedScore(double score) {
        return Math.max(0.0d, Math.min(1.0d, score));
    }
}
