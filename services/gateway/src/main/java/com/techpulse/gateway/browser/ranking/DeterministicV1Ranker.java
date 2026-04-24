package com.techpulse.gateway.browser.ranking;

import java.util.ArrayList;
import java.util.List;

public final class DeterministicV1Ranker implements Ranker {
    public static final String ID = "deterministic_v1";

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
                            candidate.id(), candidate.label(), candidate.score(), rank++));
        }
        return new RankedCandidates(id(), ranked);
    }
}
