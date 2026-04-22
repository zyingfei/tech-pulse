package com.techpulse.graph.adjacency.grpc;

import com.techpulse.proto.graph.Adjacency;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GetGraphSummaryRequest;
import com.techpulse.proto.graph.GetGraphSummaryResponse;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.graph.GraphSummary;
import com.techpulse.proto.registry.RelationRef;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@GrpcService
public class GraphServiceImpl extends GraphServiceGrpc.GraphServiceImplBase {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public GraphServiceImpl(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void getRelatedTechnologies(
            GetRelatedTechnologiesRequest request,
            StreamObserver<GetRelatedTechnologiesResponse> responseObserver) {
        String entityId = request.getEntityId();
        int limit = request.getLimit() > 0 ? request.getLimit() : 10;

        MapSqlParameterSource params =
                new MapSqlParameterSource("entityId", entityId).addValue("limit", limit);

        // Per-relation-type quota computed from the actual number of types
        // present for THIS entity, so single-type entities (e.g. AWS has
        // only used_with) aren't artificially capped at a share that
        // assumes a multi-type distribution. When N types exist, each
        // relation gets ceil(limit/N) slots; the outer LIMIT then trims
        // the merged top-by-weight stream to what the caller asked for.
        String sql =
                """
                WITH type_count AS (
                    SELECT GREATEST(COUNT(DISTINCT ta.relation_type), 1) AS n
                    FROM tech_adjacency ta
                    JOIN technology t ON t.id = ta.to_tech_id
                    WHERE ta.from_tech_id = :entityId
                      AND t.suppressed_at IS NULL
                      AND COALESCE(t.quality_score, 0.0) >= 0.05
                ),
                ranked AS (
                    SELECT ta.to_tech_id, ta.relation_type, ta.weight,
                           ROW_NUMBER() OVER (
                               PARTITION BY ta.relation_type
                               ORDER BY ta.weight DESC
                           ) AS rn
                    FROM tech_adjacency ta
                    JOIN technology t ON t.id = ta.to_tech_id
                    WHERE ta.from_tech_id = :entityId
                      AND t.suppressed_at IS NULL
                      AND COALESCE(t.quality_score, 0.0) >= 0.05
                )
                SELECT r.to_tech_id, r.relation_type, r.weight
                FROM ranked r, type_count tc
                WHERE r.rn <= CEIL(CAST(:limit AS FLOAT) / tc.n)
                ORDER BY r.weight DESC
                LIMIT :limit
                """;

        List<Adjacency> related = new ArrayList<>();
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    Adjacency adj =
                            Adjacency.newBuilder()
                                    .setToEntityId(rs.getString("to_tech_id"))
                                    .setRelationRef(
                                            RelationRef.newBuilder()
                                                    .setKey(rs.getString("relation_type"))
                                                    .build())
                                    .setWeight(rs.getFloat("weight"))
                                    .build();
                    related.add(adj);
                });

        responseObserver.onNext(
                GetRelatedTechnologiesResponse.newBuilder().addAllRelated(related).build());
        responseObserver.onCompleted();
    }

    @Override
    public void getGraphSummary(
            GetGraphSummaryRequest request,
            StreamObserver<GetGraphSummaryResponse> responseObserver) {
        String entityId = request.getEntityId();

        MapSqlParameterSource params = new MapSqlParameterSource("entityId", entityId);

        // Join technology so suppressed entities return the empty-summary
        // fallback instead of exposing their cached graph features.
        String sql =
                """
                SELECT gf.pagerank, gf.bridge_score, gf.community_size
                FROM tech_graph_feature gf
                JOIN technology t ON t.id = gf.tech_id
                WHERE gf.tech_id = :entityId
                  AND t.suppressed_at IS NULL
                ORDER BY gf.computed_at DESC
                LIMIT 1
                """;

        GraphSummary.Builder builder = GraphSummary.newBuilder().setEntityId(entityId);
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    builder.setPagerank(rs.getFloat("pagerank"))
                            .setBridgeScore(rs.getFloat("bridge_score"))
                            .setRelatedCount(rs.getInt("community_size"));
                });

        responseObserver.onNext(
                GetGraphSummaryResponse.newBuilder().setSummary(builder.build()).build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchGetGraphSummary(
            BatchGetGraphSummaryRequest request,
            StreamObserver<BatchGetGraphSummaryResponse> responseObserver) {
        List<String> entityIds = request.getEntityIdsList();
        if (entityIds.isEmpty()) {
            responseObserver.onNext(BatchGetGraphSummaryResponse.newBuilder().build());
            responseObserver.onCompleted();
            return;
        }

        MapSqlParameterSource params = new MapSqlParameterSource("ids", entityIds);

        // DISTINCT ON picks the most recent snapshot per entity. Join
        // technology so suppressed entities simply fall through to the
        // zero-filled fallback below.
        String sql =
                """
                SELECT DISTINCT ON (gf.tech_id)
                    gf.tech_id,
                    gf.pagerank,
                    gf.bridge_score,
                    gf.community_size
                FROM tech_graph_feature gf
                JOIN technology t ON t.id = gf.tech_id
                WHERE gf.tech_id IN (:ids)
                  AND t.suppressed_at IS NULL
                ORDER BY gf.tech_id, gf.computed_at DESC
                """;

        Map<String, GraphSummary> byId = new HashMap<>();
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    String id = rs.getString("tech_id");
                    byId.put(
                            id,
                            GraphSummary.newBuilder()
                                    .setEntityId(id)
                                    .setPagerank(rs.getFloat("pagerank"))
                                    .setBridgeScore(rs.getFloat("bridge_score"))
                                    .setRelatedCount(rs.getInt("community_size"))
                                    .build());
                });

        List<GraphSummary> summaries = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String id : entityIds) {
            GraphSummary gs = byId.get(id);
            if (gs != null) {
                summaries.add(gs);
            } else {
                missing.add(id);
                // Return zero-filled summary so callers don't need null checks.
                summaries.add(GraphSummary.newBuilder().setEntityId(id).build());
            }
        }

        responseObserver.onNext(
                BatchGetGraphSummaryResponse.newBuilder()
                        .addAllSummaries(summaries)
                        .addAllMissingIds(missing)
                        .build());
        responseObserver.onCompleted();
    }
}
