package com.techpulse.insight.grpc;

import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.Adjacency;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphSummary;
import com.techpulse.proto.insight.BatchExplainRecommendationRequest;
import com.techpulse.proto.insight.BatchExplainRecommendationResponse;
import com.techpulse.proto.insight.ExplainRankingRequest;
import com.techpulse.proto.insight.ExplainRankingResponse;
import com.techpulse.proto.insight.ExplainRecommendationRequest;
import com.techpulse.proto.insight.ExplainRecommendationResponse;
import com.techpulse.proto.insight.InsightServiceGrpc;
import com.techpulse.proto.insight.StructuredExplanation;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendSummary;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.devh.boot.grpc.server.service.GrpcService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@GrpcService
public class InsightServiceImpl extends InsightServiceGrpc.InsightServiceImplBase {
    private static final Logger log = LoggerFactory.getLogger(InsightServiceImpl.class);

    private final InsightGrpcClients clients;

    public InsightServiceImpl(InsightGrpcClients clients) {
        this.clients = clients;
    }

    @Override
    public void explainRecommendation(
            ExplainRecommendationRequest request,
            StreamObserver<ExplainRecommendationResponse> responseObserver) {
        Map<String, StructuredExplanation> built =
                buildExplanations(List.of(request), request.getRequestContext());
        StructuredExplanation explanation =
                built.getOrDefault(request.getEntityId(), stubExplanation(request));
        responseObserver.onNext(
                ExplainRecommendationResponse.newBuilder()
                        .setExplanation(explanation)
                        .putMetadataTags("entity_id", request.getEntityId())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchExplainRecommendation(
            BatchExplainRecommendationRequest request,
            StreamObserver<BatchExplainRecommendationResponse> responseObserver) {
        Map<String, StructuredExplanation> built =
                buildExplanations(request.getItemsList(), request.getRequestContext());
        BatchExplainRecommendationResponse.Builder response =
                BatchExplainRecommendationResponse.newBuilder();
        for (ExplainRecommendationRequest item : request.getItemsList()) {
            StructuredExplanation explanation =
                    built.getOrDefault(item.getEntityId(), stubExplanation(item));
            response.putExplanations(item.getEntityId(), explanation);
        }
        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void explainRanking(
            ExplainRankingRequest request,
            StreamObserver<ExplainRankingResponse> responseObserver) {
        StructuredExplanation explanation =
                StructuredExplanation.newBuilder()
                        .setSummary("Ranking explanation for " + request.getEntityId())
                        .setPrimaryReasonRef(request.getReasonRef())
                        .build();
        responseObserver.onNext(
                ExplainRankingResponse.newBuilder().setExplanation(explanation).build());
        responseObserver.onCompleted();
    }

    private Map<String, StructuredExplanation> buildExplanations(
            List<ExplainRecommendationRequest> items, RequestContext context) {
        if (items.isEmpty()) {
            return Map.of();
        }

        List<String> entityIds = new ArrayList<>(items.size());
        for (ExplainRecommendationRequest item : items) {
            if (!item.getEntityId().isEmpty()) {
                entityIds.add(item.getEntityId());
            }
        }
        if (entityIds.isEmpty()) {
            return Map.of();
        }

        Map<String, Entity> entitiesById = new HashMap<>(fetchEntities(entityIds, context));
        Map<String, TrendSummary> trendsById = fetchTrendSummaries(entityIds, context);
        Map<String, GraphSummary> graphsById = fetchGraphSummaries(entityIds, context);

        // Second-pass entity fetch for the top neighbors of each graph summary, so
        // bullets can print "Commonly used with Docker, Helm" instead of raw UUIDs.
        List<String> neighborIds = new ArrayList<>();
        for (GraphSummary gs : graphsById.values()) {
            int seen = 0;
            for (Adjacency adj : gs.getAdjacentEntitiesList()) {
                String id = adj.getToEntityId();
                if (!id.isEmpty() && !entitiesById.containsKey(id)) {
                    neighborIds.add(id);
                    if (++seen >= 5) break;
                }
            }
        }
        if (!neighborIds.isEmpty()) {
            entitiesById.putAll(fetchEntities(neighborIds, context));
        }

        Map<String, StructuredExplanation> out = new HashMap<>();
        for (ExplainRecommendationRequest item : items) {
            String eid = item.getEntityId();
            Entity entity = entitiesById.get(eid);
            TrendSummary trend = trendsById.get(eid);
            GraphSummary graph = graphsById.get(eid);
            out.put(eid, assembleExplanation(item, entity, trend, graph, entitiesById));
        }
        return out;
    }

    private StructuredExplanation assembleExplanation(
            ExplainRecommendationRequest request,
            Entity entity,
            TrendSummary trend,
            GraphSummary graph,
            Map<String, Entity> entitiesById) {
        String displayName = displayNameOf(entity, request.getEntityId());

        StructuredExplanation.Builder builder =
                StructuredExplanation.newBuilder()
                        .setSummary(summaryFor(displayName, trend, graph))
                        .setPrimaryReasonRef(request.getReasonRef())
                        .addAllSupportingReasonRefs(request.getEvidenceReasonRefsList());

        for (String bullet : bulletsFor(entity, trend, graph, entitiesById)) {
            builder.addBullets(bullet);
        }
        return builder.build();
    }

    private static String summaryFor(String displayName, TrendSummary trend, GraphSummary graph) {
        if (trend != null && trend.getBreakoutScore() >= 0.6f) {
            return String.format(
                    Locale.ROOT,
                    "%s is breaking out — recent mentions are climbing sharply.",
                    displayName);
        }
        if (trend != null && trend.getMomentumScore() >= 0.5f) {
            return String.format(Locale.ROOT, "%s has strong recent momentum.", displayName);
        }
        if (graph != null && graph.getRelatedCount() >= 5) {
            return String.format(
                    Locale.ROOT,
                    "%s sits at the center of a busy cluster of related technologies.",
                    displayName);
        }
        return String.format(Locale.ROOT, "Why %s is recommended for you.", displayName);
    }

    private static List<String> bulletsFor(
            Entity entity,
            TrendSummary trend,
            GraphSummary graph,
            Map<String, Entity> entitiesById) {
        List<String> bullets = new ArrayList<>();

        if (entity != null) {
            String category =
                    entity.hasCategoryRef()
                            ? entity.getCategoryRef().getKey()
                            : entity.getCategory();
            if (category != null && !category.isBlank()) {
                bullets.add("Category: " + category);
            }
            if (!entity.getDescription().isBlank()) {
                bullets.add(firstSentence(entity.getDescription()));
            }
        }

        if (trend != null) {
            if (trend.getGrowthScore() > 0f) {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Growth score %.2f over the recent window.",
                                trend.getGrowthScore()));
            }
            if (trend.getBreakoutScore() >= 0.6f) {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Breakout signal %.2f — unusually fast pickup in mentions.",
                                trend.getBreakoutScore()));
            } else if (trend.getMomentumScore() >= 0.5f) {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Momentum %.2f — sustained interest across the window.",
                                trend.getMomentumScore()));
            }
            if (trend.getDiscussionVelocity() > 0f) {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Discussion velocity %.2f — active in HN / community feeds.",
                                trend.getDiscussionVelocity()));
            }
        }

        if (graph != null && graph.getRelatedCount() > 0) {
            List<String> neighborNames = topNeighborNames(graph, entitiesById, 3);
            if (!neighborNames.isEmpty()) {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Commonly used with %s (%d related technologies total).",
                                String.join(", ", neighborNames),
                                graph.getRelatedCount()));
            } else {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Connected to %d related technologies.",
                                graph.getRelatedCount()));
            }
            if (graph.getCentralityScore() > 0f) {
                bullets.add(
                        String.format(
                                Locale.ROOT,
                                "Network centrality %.2f — a well-connected node in the graph.",
                                graph.getCentralityScore()));
            }
        }

        return bullets;
    }

    private static List<String> topNeighborNames(
            GraphSummary graph, Map<String, Entity> entitiesById, int limit) {
        List<Adjacency> adjacents = new ArrayList<>(graph.getAdjacentEntitiesList());
        adjacents.sort((a, b) -> Float.compare(b.getWeight(), a.getWeight()));

        List<String> names = new ArrayList<>();
        for (Adjacency adj : adjacents) {
            if (names.size() >= limit) break;
            Entity neighbor = entitiesById.get(adj.getToEntityId());
            String name = displayNameOf(neighbor, adj.getToEntityId());
            if (!name.isBlank() && !names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

    private Map<String, Entity> fetchEntities(List<String> ids, RequestContext context) {
        try {
            BatchEntityResponse response =
                    clients.catalog()
                            .batchGetEntities(
                                    BatchGetEntitiesRequest.newBuilder()
                                            .addAllIds(ids)
                                            .setContext(context)
                                            .build());
            Map<String, Entity> out = new HashMap<>();
            for (Entity e : response.getEntitiesList()) {
                out.put(e.getId(), e);
            }
            return out;
        } catch (StatusRuntimeException ex) {
            if (Status.Code.UNAVAILABLE.equals(ex.getStatus().getCode())) {
                log.warn("[insight] catalog unavailable — explanations will degrade");
                return Map.of();
            }
            throw ex;
        }
    }

    private Map<String, TrendSummary> fetchTrendSummaries(
            List<String> ids, RequestContext context) {
        try {
            BatchGetTrendSummaryResponse response =
                    clients.trend()
                            .batchGetTrendSummary(
                                    BatchGetTrendSummaryRequest.newBuilder()
                                            .addAllEntityIds(ids)
                                            .setContext(context)
                                            .build());
            Map<String, TrendSummary> out = new HashMap<>();
            for (TrendSummary ts : response.getSummariesList()) {
                out.put(ts.getEntityId(), ts);
            }
            return out;
        } catch (StatusRuntimeException ex) {
            if (Status.Code.UNAVAILABLE.equals(ex.getStatus().getCode())) {
                log.warn("[insight] trend-service unavailable — skipping trend bullets");
                return Map.of();
            }
            throw ex;
        }
    }

    private Map<String, GraphSummary> fetchGraphSummaries(
            List<String> ids, RequestContext context) {
        try {
            BatchGetGraphSummaryResponse response =
                    clients.graph()
                            .batchGetGraphSummary(
                                    BatchGetGraphSummaryRequest.newBuilder()
                                            .addAllEntityIds(ids)
                                            .setContext(context)
                                            .build());
            Map<String, GraphSummary> out = new HashMap<>();
            for (GraphSummary gs : response.getSummariesList()) {
                out.put(gs.getEntityId(), gs);
            }
            return out;
        } catch (StatusRuntimeException ex) {
            if (Status.Code.UNAVAILABLE.equals(ex.getStatus().getCode())) {
                log.warn("[insight] graph-service unavailable — skipping graph bullets");
                return Map.of();
            }
            throw ex;
        }
    }

    private static StructuredExplanation stubExplanation(ExplainRecommendationRequest request) {
        return StructuredExplanation.newBuilder()
                .setSummary("Insight for " + request.getEntityId())
                .setPrimaryReasonRef(request.getReasonRef())
                .addAllSupportingReasonRefs(request.getEvidenceReasonRefsList())
                .build();
    }

    private static String displayNameOf(Entity entity, String fallbackId) {
        if (entity == null) return fallbackId;
        if (!entity.getCanonicalName().isBlank()) return entity.getCanonicalName();
        if (!entity.getName().isBlank()) return entity.getName();
        return fallbackId;
    }

    private static String firstSentence(String description) {
        String trimmed = description.strip();
        int cut = -1;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '.' || c == '!' || c == '?') {
                cut = i + 1;
                break;
            }
        }
        String first = cut > 0 ? trimmed.substring(0, cut) : trimmed;
        if (first.length() > 220) {
            first = first.substring(0, 217) + "...";
        }
        return first;
    }
}
