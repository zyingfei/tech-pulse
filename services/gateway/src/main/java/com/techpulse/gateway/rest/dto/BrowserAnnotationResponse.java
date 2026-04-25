package com.techpulse.gateway.rest.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.browser.linking.EntityLinkingResult;

import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record BrowserAnnotationResponse(
        String headStatus,
        List<AnnotationEntity> pageEntities,
        List<AnnotationAlternative> alternatives,
        List<AnnotationRelation> graphRelations,
        List<AnnotationBridgeSuggestion> bridgeSuggestions,
        List<AnnotationMemoryRecall> memoryRecall,
        List<AnnotationSearchLink> searchLinks,
        List<Recommendation> recommendations,
        RankingTelemetry rankers,
        Metadata metadata,
        AnnotationDebug debug) {
    public record AnnotationEntity(
            String id, String label, double score, String description, String source) {}

    public record AnnotationAlternative(String id, String title, String summary, String url) {}

    public record AnnotationRelation(
            String id,
            String from,
            String to,
            String type,
            String reasonCode,
            double rerankedScore) {}

    public record AnnotationBridgeSuggestion(
            String id, String title, String reason, double confidence) {}

    public record AnnotationMemoryRecall(String id, String label, String snippet) {}

    public record AnnotationSearchLink(String id, String title, String url) {}

    public record Recommendation(
            String entityId, String canonicalName, double score, List<String> reasonCodes) {}

    public record RankingTelemetry(
            String active,
            String shadow,
            List<RankingScore> activeScores,
            List<RankingScore> shadowScores,
            List<RankingDiff> rankDiff) {}

    public record RankingScore(String id, double score, int rank) {}

    public record RankingDiff(String id, int activeRank, int shadowRank, int delta) {}

    public record Metadata(
            String requestId,
            String generatedAt,
            String surfaceScope,
            String modelFamily,
            String modelVersion,
            boolean scorerFallback) {}

    public record UnresolvedTechEntity(String surface, List<String> evidence) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AnnotationDebug(
            Map<String, List<SignalSource>> candidateProvenance,
            Map<String, List<String>> candidateSources,
            List<UnresolvedTechEntity> unresolvedTechEntities,
            EntityLinkingResult entityLinkingResult) {}
}
