package com.techpulse.entity.catalog.embedding;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "techpulse.catalog.embedding")
public record CatalogEmbeddingProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("/app/models/all-MiniLM-L6-v2") String modelPath,
        @DefaultValue("model.onnx") String modelName,
        @DefaultValue("/app/models/all-MiniLM-L6-v2") String tokenizerPath,
        @DefaultValue("all-MiniLM-L6-v2") String modelVersion,
        @DefaultValue("256") int maxLength,
        @DefaultValue("2") int predictorPoolSize,
        @DefaultValue("true") boolean modelZooFallback,
        @DefaultValue("djl://ai.djl.huggingface.onnxruntime/sentence-transformers/all-MiniLM-L6-v2")
                String modelZooUrl) {}
