package com.techpulse.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "techpulse.control-plane")
public record ControlPlaneProperties(
        String rankingPolicyKey,
        String rankingPolicyVersion,
        String featureSetKey,
        String featureSetVersion,
        String modelKey,
        String modelVersion,
        String taxonomyVersion) {

    public ControlPlaneProperties {
        if (rankingPolicyKey == null) rankingPolicyKey = "default-prod-v1";
        if (rankingPolicyVersion == null) rankingPolicyVersion = "";
        if (featureSetKey == null) featureSetKey = "v1";
        if (featureSetVersion == null) featureSetVersion = "";
        if (modelKey == null) modelKey = "baseline-linear-v1";
        if (modelVersion == null) modelVersion = "v1";
        if (taxonomyVersion == null) taxonomyVersion = "taxonomy:v1";
    }
}
