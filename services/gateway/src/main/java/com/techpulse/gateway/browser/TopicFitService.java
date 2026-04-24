package com.techpulse.gateway.browser;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.BatchGetEmbeddingsRequest;
import com.techpulse.proto.catalog.BatchGetEmbeddingsResponse;
import com.techpulse.proto.catalog.EmbedTextRequest;
import com.techpulse.proto.catalog.EmbedTextResponse;
import com.techpulse.proto.catalog.EntityEmbedding;
import com.techpulse.proto.common.RequestContext;
import io.grpc.StatusRuntimeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class TopicFitService {
    private static final Logger log = LoggerFactory.getLogger(TopicFitService.class);

    private final InternalGrpcClients grpcClients;
    private final TopicFitProperties properties;
    private final Cache<String, CachedEmbedding> embeddingCache;

    public TopicFitService(InternalGrpcClients grpcClients, TopicFitProperties properties) {
        this.grpcClients = grpcClients;
        this.properties = properties;
        this.embeddingCache =
                Caffeine.newBuilder().maximumSize(20_000).expireAfterAccess(Duration.ofHours(6)).build();
    }

    public Map<String, Double> fitScores(
            String pageText, Collection<String> entityIds, RequestContext context) {
        if (!properties.enabled() || entityIds == null || entityIds.isEmpty()) {
            return Map.of();
        }

        String normalizedPageText = truncate(normalizeWhitespace(pageText), properties.pageTextCharBudget());
        if (normalizedPageText.isBlank()) {
            return Map.of();
        }

        try {
            EmbedTextResponse response =
                    grpcClients
                            .getCatalogServiceStub()
                            .withDeadlineAfter(properties.timeoutMs(), TimeUnit.MILLISECONDS)
                            .embedText(
                                    EmbedTextRequest.newBuilder()
                                            .setContext(context)
                                            .setText(normalizedPageText)
                                            .build());
            if (response.getDegraded() || response.getEmbeddingCount() == 0) {
                log.warn(
                        "browser annotate degraded=topic_fit reason=embed_text_unavailable model_version={}",
                        response.getModelVersion());
                return Map.of();
            }

            float[] pageEmbedding = toArray(response.getEmbeddingList());
            if (l2Norm(pageEmbedding) == 0.0d) {
                return Map.of();
            }

            Map<String, CachedEmbedding> entityEmbeddings = loadEmbeddings(entityIds, context);
            Map<String, Double> fitScores = new LinkedHashMap<>();
            for (String entityId : entityIds) {
                CachedEmbedding entityEmbedding = entityEmbeddings.get(entityId);
                if (entityEmbedding == null || entityEmbedding.embedding().length == 0) {
                    continue;
                }
                if (!entityEmbedding.modelVersion().isBlank()
                        && !response.getModelVersion().isBlank()
                        && !entityEmbedding.modelVersion().equals(response.getModelVersion())) {
                    continue;
                }
                double cosine = cosine(pageEmbedding, entityEmbedding.embedding());
                if (Double.isFinite(cosine)) {
                    fitScores.put(entityId, cosine);
                }
            }
            return fitScores;
        } catch (StatusRuntimeException e) {
            log.warn("browser annotate degraded=topic_fit reason={}", e.getStatus());
            return Map.of();
        } catch (Exception e) {
            log.warn("browser annotate degraded=topic_fit reason={}", e.getMessage());
            return Map.of();
        }
    }

    private Map<String, CachedEmbedding> loadEmbeddings(
            Collection<String> entityIds, RequestContext context) {
        Map<String, CachedEmbedding> embeddings = new LinkedHashMap<>();
        List<String> missingIds = new ArrayList<>();
        for (String entityId : entityIds) {
            if (entityId == null || entityId.isBlank()) {
                continue;
            }
            CachedEmbedding cached = embeddingCache.getIfPresent(entityId);
            if (cached != null) {
                embeddings.put(entityId, cached);
            } else {
                missingIds.add(entityId);
            }
        }

        if (missingIds.isEmpty()) {
            return embeddings;
        }

        BatchGetEmbeddingsResponse response =
                grpcClients
                        .getCatalogServiceStub()
                        .withDeadlineAfter(properties.timeoutMs(), TimeUnit.MILLISECONDS)
                        .batchGetEmbeddings(
                                BatchGetEmbeddingsRequest.newBuilder()
                                        .addAllIds(missingIds)
                                        .setContext(context)
                                        .build());
        for (EntityEmbedding embedding : response.getEmbeddingsList()) {
            CachedEmbedding cached =
                    new CachedEmbedding(
                            toArray(embedding.getEmbeddingList()), embedding.getModelVersion());
            embeddings.put(embedding.getId(), cached);
            embeddingCache.put(embedding.getId(), cached);
        }
        return embeddings;
    }

    private static double cosine(float[] left, float[] right) {
        if (left.length == 0 || left.length != right.length) {
            return Double.NaN;
        }
        double numerator = 0.0d;
        double leftNorm = 0.0d;
        double rightNorm = 0.0d;
        for (int i = 0; i < left.length; i++) {
            numerator += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        if (leftNorm == 0.0d || rightNorm == 0.0d) {
            return Double.NaN;
        }
        double cosine = numerator / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
        return Math.max(0.0d, Math.min(1.0d, cosine));
    }

    private static float[] toArray(List<Float> values) {
        float[] array = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            array[i] = values.get(i);
        }
        return array;
    }

    private static double l2Norm(float[] vector) {
        double sumSquares = 0.0d;
        for (float value : vector) {
            sumSquares += value * value;
        }
        return Math.sqrt(sumSquares);
    }

    private static String normalizeWhitespace(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value == null ? "" : value;
        }
        return value.substring(0, maxChars);
    }

    private record CachedEmbedding(float[] embedding, String modelVersion) {}
}
