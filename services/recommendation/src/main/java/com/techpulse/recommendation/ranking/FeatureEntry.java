package com.techpulse.recommendation.ranking;

/**
 * A single feature value with its associated confidence.
 *
 * @param value raw measured signal
 * @param confidence evidence strength [0, 1]
 */
public record FeatureEntry(double value, double confidence) {

    public static final FeatureEntry ZERO = new FeatureEntry(0.0, 1.0);

    /** Missing feature sentinel — confidence 0 matches Python training's np.zeros default. */
    public static final FeatureEntry MISSING = new FeatureEntry(0.0, 0.0);

    /** Returns the contribution of this feature given its weight: value × weight × confidence. */
    public double contribution(double weight) {
        return value * weight * confidence;
    }
}
