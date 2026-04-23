package com.techpulse.entity.catalog.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import ai.djl.translate.TranslateException;
import org.junit.jupiter.api.Test;

class DjlTextEmbeddingServiceTest {

    @Test
    void normalizesPredictorOutputToUnitLength() {
        DjlTextEmbeddingService service =
                new DjlTextEmbeddingService(
                        properties(),
                        text -> {
                            float[] vector = new float[TextEmbeddingService.EMBEDDING_DIMENSION];
                            vector[0] = 3.0f;
                            vector[1] = 4.0f;
                            return vector;
                        });

        TextEmbeddingService.EmbeddingResult result = service.embed("hello");

        assertThat(result.degraded()).isFalse();
        assertThat(result.embedding()).hasSize(TextEmbeddingService.EMBEDDING_DIMENSION);
        assertThat(l2Norm(result.embedding())).isCloseTo(1.0d, within(1.0e-6d));
    }

    @Test
    void longInputReturnsEmbeddingWithoutThrowing() {
        DjlTextEmbeddingService service =
                new DjlTextEmbeddingService(
                        properties(),
                        text -> {
                            float[] vector = new float[TextEmbeddingService.EMBEDDING_DIMENSION];
                            vector[0] = 1.0f;
                            return vector;
                        });

        TextEmbeddingService.EmbeddingResult result = service.embed("token ".repeat(300));

        assertThat(result.degraded()).isFalse();
        assertThat(result.embedding()).hasSize(TextEmbeddingService.EMBEDDING_DIMENSION);
    }

    @Test
    void emptyStringReturnsZeroVectorWithoutDegrading() {
        DjlTextEmbeddingService service =
                new DjlTextEmbeddingService(
                        properties(),
                        text -> {
                            throw new TranslateException("should not be called");
                        });

        TextEmbeddingService.EmbeddingResult result = service.embed("   ");

        assertThat(result.degraded()).isFalse();
        assertThat(result.embedding()).hasSize(TextEmbeddingService.EMBEDDING_DIMENSION);
        assertThat(l2Norm(result.embedding())).isEqualTo(0.0d);
    }

    private static CatalogEmbeddingProperties properties() {
        return new CatalogEmbeddingProperties(
                true,
                "/tmp/unused-model",
                "model.onnx",
                "/tmp/unused-tokenizer",
                "all-MiniLM-L6-v2",
                256,
                2,
                false,
                "djl://ai.djl.huggingface.onnxruntime/sentence-transformers/all-MiniLM-L6-v2");
    }

    private static double l2Norm(float[] vector) {
        double sumSquares = 0.0d;
        for (float value : vector) {
            sumSquares += value * value;
        }
        return Math.sqrt(sumSquares);
    }
}
