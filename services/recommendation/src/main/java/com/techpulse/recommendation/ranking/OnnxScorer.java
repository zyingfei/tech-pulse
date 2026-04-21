package com.techpulse.recommendation.ranking;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Scores candidate entities using an ONNX model.
 *
 * <p>Loads the feature ordering from a feature schema (written at training time) rather than from
 * the live database, ensuring the model always sees features in the order it was trained on.
 *
 * <p>Not a Spring {@code @Component} — instantiated by {@link ScorerFactory} when a ranking policy
 * references a model via {@code model_ref}.
 */
public class OnnxScorer implements Scorer, AutoCloseable {

    private final OrtEnvironment env;
    private final OrtSession session;
    private final List<String> featureOrder;
    private final String inputName;

    /**
     * @param modelPath path to the .onnx model file
     * @param featureOrder ordered feature names matching the model's training schema
     */
    public OnnxScorer(Path modelPath, List<String> featureOrder) throws OrtException {
        this.env = OrtEnvironment.getEnvironment();
        this.session = env.createSession(modelPath.toString());
        this.featureOrder = List.copyOf(featureOrder);
        this.inputName = session.getInputNames().iterator().next();
    }

    @Override
    public List<ScoredCandidate> score(
            List<String> entityIds,
            Map<String, Map<String, FeatureEntry>> features,
            Map<String, Double> weights) {

        int n = entityIds.size();
        int nFeatures = featureOrder.size();
        int nCols = nFeatures * 2; // values then confidences

        // Build dense input tensor: [values..., confidences...]
        float[][] input = new float[n][nCols];
        for (int i = 0; i < n; i++) {
            Map<String, FeatureEntry> entityFeatures =
                    features.getOrDefault(entityIds.get(i), Map.of());
            for (int j = 0; j < nFeatures; j++) {
                FeatureEntry fe =
                        entityFeatures.getOrDefault(featureOrder.get(j), FeatureEntry.ZERO);
                input[i][j] = (float) fe.value();
                input[i][nFeatures + j] = (float) fe.confidence();
            }
        }

        try {
            OnnxTensor tensor = OnnxTensor.createTensor(env, input);
            OrtSession.Result result = session.run(Map.of(inputName, tensor));

            // Extract scores from first output
            float[][] output = (float[][]) result.get(0).getValue();
            List<ScoredCandidate> candidates = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                candidates.add(
                        new ScoredCandidate(
                                entityIds.get(i),
                                output[i][0],
                                features.getOrDefault(entityIds.get(i), Map.of())));
            }

            tensor.close();
            result.close();
            return candidates;

        } catch (OrtException e) {
            throw new RuntimeException("ONNX inference failed", e);
        }
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (OrtException e) {
            // best-effort cleanup
        }
    }
}
