package com.techpulse.entity.catalog.embedding;

public interface TextEmbeddingService {
    int EMBEDDING_DIMENSION = 384;

    EmbeddingResult embed(String text);

    record EmbeddingResult(float[] embedding, String modelVersion, boolean degraded) {}
}
