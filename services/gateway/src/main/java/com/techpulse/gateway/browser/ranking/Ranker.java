package com.techpulse.gateway.browser.ranking;

public interface Ranker {
    String id();

    RankedCandidates rank(CandidateSet candidates, FeatureMap features);
}
