package com.techpulse.entity.catalog.embedding;

import ai.djl.ModelException;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.djl.huggingface.translator.TextEmbeddingTranslator;
import ai.djl.inference.Predictor;
import ai.djl.repository.zoo.Criteria;
import ai.djl.repository.zoo.ZooModel;
import ai.djl.translate.TranslateException;
import jakarta.annotation.PreDestroy;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DjlTextEmbeddingService implements TextEmbeddingService {
    private static final Logger log = LoggerFactory.getLogger(DjlTextEmbeddingService.class);

    private final CatalogEmbeddingProperties properties;
    private final EmbeddingBackend backend;

    @Autowired
    public DjlTextEmbeddingService(CatalogEmbeddingProperties properties) {
        this(properties, createBackend(properties));
    }

    DjlTextEmbeddingService(CatalogEmbeddingProperties properties, EmbeddingBackend backend) {
        this.properties = properties;
        this.backend = backend;
    }

    @Override
    public EmbeddingResult embed(String text) {
        if (text == null || text.isBlank()) {
            return new EmbeddingResult(
                    new float[EMBEDDING_DIMENSION], properties.modelVersion(), false);
        }

        try {
            float[] embedding = normalize(backend.predict(text));
            if (embedding.length != EMBEDDING_DIMENSION) {
                log.warn(
                        "catalog embed returned unexpected dimension={} expected={}",
                        embedding.length,
                        EMBEDDING_DIMENSION);
                return new EmbeddingResult(
                        new float[EMBEDDING_DIMENSION], properties.modelVersion(), true);
            }
            return new EmbeddingResult(embedding, properties.modelVersion(), false);
        } catch (Exception e) {
            log.warn("catalog embed degraded=true model_version={} reason={}", properties.modelVersion(), e.getMessage());
            return new EmbeddingResult(new float[EMBEDDING_DIMENSION], properties.modelVersion(), true);
        }
    }

    @PreDestroy
    void close() {
        try {
            backend.close();
        } catch (IOException e) {
            log.debug("catalog embed cleanup failed: {}", e.getMessage());
        }
    }

    private static EmbeddingBackend createBackend(CatalogEmbeddingProperties properties) {
        if (!properties.enabled()) {
            return new UnavailableBackend("embedding disabled");
        }

        Path modelPath = Path.of(properties.modelPath());
        Path tokenizerPath = Path.of(properties.tokenizerPath());
        boolean localReady = Files.exists(modelPath) && Files.exists(tokenizerPath);

        if (!localReady && !properties.modelZooFallback()) {
            log.error(
                    "catalog embed local artifact missing (model={}, tokenizer={}) and modelZooFallback=false",
                    modelPath,
                    tokenizerPath);
            return new UnavailableBackend("local model artifact missing");
        }

        try {
            Criteria<String, float[]> criteria;
            if (localReady) {
                HuggingFaceTokenizer tokenizer =
                        HuggingFaceTokenizer.builder()
                                .optTokenizerPath(tokenizerPath)
                                .optMaxLength(properties.maxLength())
                                .optPadding(true)
                                .optPadToMaxLength()
                                .optTruncation(true)
                                .build();
                TextEmbeddingTranslator translator =
                        TextEmbeddingTranslator.builder(tokenizer)
                                .optPoolingMode("mean")
                                .optNormalize(true)
                                .build();
                criteria =
                        Criteria.builder()
                                .setTypes(String.class, float[].class)
                                .optEngine("OnnxRuntime")
                                .optModelPath(modelPath)
                                .optModelName(properties.modelName())
                                .optTranslator(translator)
                                .build();
            } else {
                // Fall back to the DJL model zoo — downloads and caches on first
                // use under ~/.djl.ai. DJL wires up the tokenizer + translator
                // from the model metadata, so we don't need to build our own.
                log.warn(
                        "catalog embed local artifact missing — falling back to model zoo url={} (first request will download and cache)",
                        properties.modelZooUrl());
                criteria =
                        Criteria.builder()
                                .setTypes(String.class, float[].class)
                                .optEngine("OnnxRuntime")
                                .optModelUrls(properties.modelZooUrl())
                                .build();
            }
            ZooModel<String, float[]> model = criteria.loadModel();
            return new DjlEmbeddingBackend(model, properties.predictorPoolSize());
        } catch (IOException | ModelException e) {
            log.error("catalog embed model load failed: {}", e.getMessage(), e);
            return new UnavailableBackend(e.getMessage());
        }
    }

    private static float[] normalize(float[] vector) {
        if (vector == null || vector.length == 0) {
            return new float[EMBEDDING_DIMENSION];
        }
        if (vector.length != EMBEDDING_DIMENSION) {
            return vector;
        }
        double sumSquares = 0.0d;
        for (float value : vector) {
            sumSquares += value * value;
        }
        if (sumSquares <= 0.0d) {
            return new float[EMBEDDING_DIMENSION];
        }
        double norm = Math.sqrt(sumSquares);
        float[] normalized = new float[vector.length];
        for (int i = 0; i < vector.length; i++) {
            normalized[i] = (float) (vector[i] / norm);
        }
        return normalized;
    }

    interface EmbeddingBackend extends Closeable {
        float[] predict(String text) throws TranslateException;

        @Override
        default void close() throws IOException {}
    }

    private static final class DjlEmbeddingBackend implements EmbeddingBackend {
        private final ZooModel<String, float[]> model;
        private final BlockingQueue<Predictor<String, float[]>> predictors;

        private DjlEmbeddingBackend(ZooModel<String, float[]> model, int poolSize) {
            this.model = model;
            this.predictors = new ArrayBlockingQueue<>(Math.max(1, poolSize));
            for (int i = 0; i < Math.max(1, poolSize); i++) {
                predictors.add(model.newPredictor());
            }
        }

        @Override
        public float[] predict(String text) throws TranslateException {
            Predictor<String, float[]> predictor = null;
            try {
                predictor = predictors.take();
                return predictor.predict(text);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TranslateException("interrupted waiting for embedding predictor", e);
            } finally {
                if (predictor != null) {
                    predictors.offer(predictor);
                }
            }
        }

        @Override
        public void close() throws IOException {
            while (!predictors.isEmpty()) {
                Predictor<String, float[]> predictor = predictors.poll();
                if (predictor != null) {
                    predictor.close();
                }
            }
            model.close();
        }
    }

    private static final class UnavailableBackend implements EmbeddingBackend {
        private final String reason;

        private UnavailableBackend(String reason) {
            this.reason = reason == null ? "unavailable" : reason;
        }

        @Override
        public float[] predict(String text) throws TranslateException {
            throw new TranslateException(reason);
        }

        @Override
        public void close() {}
    }
}
