package com.techpulse.gateway.browser.ranking;

public interface FeatureExtractor {
    String id();

    FeatureMap features(CandidateSet candidates);
}
