package com.techpulse.gateway.browser.ranking;

import java.util.LinkedHashMap;
import java.util.Map;

public final class DeterministicV1FeatureExtractor implements FeatureExtractor {
    public static final String ID = "deterministic_v1";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public FeatureMap features(CandidateSet candidates) {
        Map<String, Map<String, Double>> featuresByCandidate = new LinkedHashMap<>();
        for (CandidateSet.Candidate candidate : candidates.candidates()) {
            featuresByCandidate.put(candidate.id(), Map.of("deterministic_score", candidate.score()));
        }
        return new FeatureMap(featuresByCandidate);
    }
}
