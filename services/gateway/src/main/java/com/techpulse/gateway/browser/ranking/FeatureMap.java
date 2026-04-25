package com.techpulse.gateway.browser.ranking;

import java.util.LinkedHashMap;
import java.util.Map;

public record FeatureMap(Map<String, Map<String, Double>> featuresByCandidate) {
    public FeatureMap {
        featuresByCandidate =
                featuresByCandidate == null
                        ? Map.of()
                        : new LinkedHashMap<>(featuresByCandidate);
    }
}
