package com.techpulse.recommendation.ranking;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Resolves the appropriate {@link Scorer} based on a policy's model reference.
 *
 * <p>NULL or {@code builtin://} model refs resolve to {@link LinearScorer}. ONNX model refs load
 * the model from the artifact path in {@code model_registry_entry} and cache it.
 *
 * <p>On any failure (missing model, ONNX error, schema mismatch), falls back to LinearScorer with a
 * warning log. The system never fails to score because of a model loading issue.
 */
@Component
public class ScorerFactory {

    private static final Logger log = LoggerFactory.getLogger(ScorerFactory.class);

    private final LinearScorer linearScorer;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, OnnxScorer> cache = new ConcurrentHashMap<>();

    public ScorerFactory(
            LinearScorer linearScorer, JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.linearScorer = linearScorer;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Resolves the scorer for a given model reference.
     *
     * @param modelRef model_registry_entry.model_id, or null for LinearScorer
     * @return the appropriate Scorer, falling back to LinearScorer on any error
     */
    public Scorer resolveScorer(String modelRef) {
        if (modelRef == null || modelRef.startsWith("builtin://")) {
            return linearScorer;
        }
        try {
            return cache.computeIfAbsent(modelRef, this::loadOnnxScorer);
        } catch (Exception e) {
            log.warn(
                    "Failed to load ONNX scorer for {}, falling back to LinearScorer", modelRef, e);
            return linearScorer;
        }
    }

    /**
     * Resolves a scorer by model lifecycle status — "active", "shadow", etc. Used by the
     * developer-facing scorer_override knob on DiscoverTechnologiesRequest so the UI can pin a
     * specific lifecycle slot (e.g. "shadow") without hard-coding a model_id.
     *
     * @return the model_id that was resolved and the corresponding scorer; model_id is empty string
     *     when no model is registered in the requested status (caller gets LinearScorer).
     */
    public ResolvedScorer resolveByStatus(String status) {
        if (status == null || status.isBlank()) {
            return new ResolvedScorer("", linearScorer);
        }
        try {
            List<Map<String, Object>> rows =
                    jdbcTemplate.queryForList(
                            "SELECT model_id FROM model_registry_entry WHERE status = ? ORDER BY created_at DESC LIMIT 1",
                            status);
            if (rows.isEmpty()) {
                log.warn("No model with status={} — falling back to LinearScorer", status);
                return new ResolvedScorer("", linearScorer);
            }
            String modelId = (String) rows.get(0).get("model_id");
            return new ResolvedScorer(modelId, resolveScorer(modelId));
        } catch (Exception e) {
            log.warn("resolveByStatus({}) failed — falling back to LinearScorer", status, e);
            return new ResolvedScorer("", linearScorer);
        }
    }

    public record ResolvedScorer(String modelId, Scorer scorer) {}

    private OnnxScorer loadOnnxScorer(String modelRef) {
        // Look up artifact_url from model_registry_entry
        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList(
                        "SELECT artifact_url FROM model_registry_entry WHERE model_id = ? AND status != 'failed'",
                        modelRef);
        if (rows.isEmpty()) {
            throw new IllegalStateException(
                    "No model_registry_entry found for model_id=" + modelRef);
        }

        String artifactUrl = (String) rows.get(0).get("artifact_url");
        Path modelPath = resolveArtifactPath(artifactUrl);

        if (!Files.exists(modelPath)) {
            throw new IllegalStateException("Model file not found: " + modelPath);
        }

        // Load feature schema from .schema.json alongside the model
        Path schemaPath =
                modelPath.resolveSibling(
                        modelPath.getFileName().toString().replace(".onnx", ".schema.json"));

        List<String> featureOrder = loadFeatureOrder(schemaPath);

        try {
            OnnxScorer scorer = new OnnxScorer(modelPath, featureOrder);
            log.info("Loaded ONNX scorer for model_id={} from {}", modelRef, modelPath);
            return scorer;
        } catch (Exception e) {
            throw new RuntimeException("Failed to create OnnxScorer for " + modelRef, e);
        }
    }

    private Path resolveArtifactPath(String artifactUrl) {
        if (artifactUrl.startsWith("file://")) {
            return Path.of(artifactUrl.substring(7));
        }
        // Future: support s3://, gs:// with download step
        return Path.of(artifactUrl);
    }

    private List<String> loadFeatureOrder(Path schemaPath) {
        if (!Files.exists(schemaPath)) {
            throw new IllegalStateException("Feature schema not found: " + schemaPath);
        }
        try {
            Map<String, Object> schema =
                    objectMapper.readValue(schemaPath.toFile(), new TypeReference<>() {});
            @SuppressWarnings("unchecked")
            List<String> columns = (List<String>) schema.get("feature_columns");
            if (columns == null || columns.isEmpty()) {
                throw new IllegalStateException("Empty feature_columns in " + schemaPath);
            }
            return columns;
        } catch (Exception e) {
            throw new RuntimeException("Failed to load feature schema from " + schemaPath, e);
        }
    }
}
