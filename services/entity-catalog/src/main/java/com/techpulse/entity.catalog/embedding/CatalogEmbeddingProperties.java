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
        /*
         * When the local modelPath is missing, optionally fall back to loading
         * the model from the DJL HuggingFace model zoo (which downloads on first
         * use and caches under $DJL_CACHE_DIR or ~/.djl.ai). Default true — makes
         * alpha testing and local dev "just work" without a separate
         * image-bake step to pre-place the ONNX artifact at /app/models.
         * Set to false in air-gapped deploys.
         */
        @DefaultValue("true") boolean modelZooFallback,
        // MUST be the OnnxRuntime zoo (ships .onnx files). The `pytorch` zoo
        // bundles `.pt` which the OnnxRuntime engine can't load.
        @DefaultValue("djl://ai.djl.huggingface.onnxruntime/sentence-transformers/all-MiniLM-L6-v2")
                String modelZooUrl) {}
