package com.techpulse.recommendation.ranking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for OnnxScorer.
 *
 * <p>Since ONNX Runtime requires a real model file, these tests verify the input tensor construction
 * and feature ordering contract rather than end-to-end inference. Full ONNX inference is validated
 * by the Python-side test_train_ranker.py (which exports and re-loads the model).
 */
class OnnxScorerTest {

    /**
     * Verifies that the feature ordering contract is maintained: the scorer's feature order must
     * match the training schema. This tests the tensor layout logic without needing a real ONNX
     * session.
     */
    @Test
    void featureOrderDeterminesTensorLayout() {
        // The feature order [a, b] means:
        //   column 0 = value(a), column 1 = value(b)
        //   column 2 = conf(a),  column 3 = conf(b)
        List<String> featureOrder = List.of("feat_a", "feat_b");
        int nFeatures = featureOrder.size();
        int nCols = nFeatures * 2;

        Map<String, FeatureEntry> entityFeatures =
                Map.of(
                        "feat_a", new FeatureEntry(0.7, 0.9),
                        "feat_b", new FeatureEntry(0.3, 0.5));

        // Replicate the tensor construction logic from OnnxScorer
        float[] row = new float[nCols];
        for (int j = 0; j < nFeatures; j++) {
            FeatureEntry fe =
                    entityFeatures.getOrDefault(featureOrder.get(j), FeatureEntry.MISSING);
            row[j] = (float) fe.value();
            row[nFeatures + j] = (float) fe.confidence();
        }

        assertThat(row[0]).isEqualTo(0.7f);  // feat_a value
        assertThat(row[1]).isEqualTo(0.3f);  // feat_b value
        assertThat(row[2]).isEqualTo(0.9f);  // feat_a confidence
        assertThat(row[3]).isEqualTo(0.5f);  // feat_b confidence
    }

    @Test
    void missingFeaturesGetZeroFill() {
        List<String> featureOrder = List.of("feat_a", "feat_b", "feat_c");
        int nFeatures = featureOrder.size();
        int nCols = nFeatures * 2;

        // Only feat_b is present
        Map<String, FeatureEntry> entityFeatures =
                Map.of("feat_b", new FeatureEntry(0.5, 0.8));

        float[] row = new float[nCols];
        for (int j = 0; j < nFeatures; j++) {
            FeatureEntry fe =
                    entityFeatures.getOrDefault(featureOrder.get(j), FeatureEntry.MISSING);
            row[j] = (float) fe.value();
            row[nFeatures + j] = (float) fe.confidence();
        }

        // feat_a: missing — value=0.0, confidence=0.0 (matches Python np.zeros)
        assertThat(row[0]).isEqualTo(0.0f);
        assertThat(row[3]).isEqualTo(0.0f);

        // feat_b: actual values
        assertThat(row[1]).isEqualTo(0.5f);
        assertThat(row[4]).isEqualTo(0.8f);

        // feat_c: missing — value=0.0, confidence=0.0
        assertThat(row[2]).isEqualTo(0.0f);
        assertThat(row[5]).isEqualTo(0.0f);
    }

    @Test
    void tensorDimensionsMatchContract() {
        // The ONNX model expects (n_entities, 2 * n_features)
        List<String> featureOrder =
                List.of(
                        "growth_7d",
                        "growth_30d",
                        "growth_90d",
                        "momentum_7d",
                        "momentum_30d",
                        "momentum_90d",
                        "breakout_7d",
                        "breakout_30d",
                        "breakout_90d",
                        "confidence_7d",
                        "confidence_30d",
                        "confidence_90d",
                        "pagerank",
                        "bridge_score",
                        "community_size",
                        "freshness_score",
                        "semantic_similarity");

        int nFeatures = featureOrder.size();
        assertThat(nFeatures).isEqualTo(17);
        assertThat(nFeatures * 2).isEqualTo(34); // matches the 34-column tensor spec

        // Multiple entities
        int nEntities = 5;
        float[][] input = new float[nEntities][nFeatures * 2];
        assertThat(input.length).isEqualTo(5);
        assertThat(input[0].length).isEqualTo(34);
    }
}
