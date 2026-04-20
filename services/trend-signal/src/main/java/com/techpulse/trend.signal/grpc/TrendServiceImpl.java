package com.techpulse.trend.signal.grpc;

import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.FreshnessSignal;
import com.techpulse.proto.trend.GetFreshnessSignalsRequest;
import com.techpulse.proto.trend.GetFreshnessSignalsResponse;
import com.techpulse.proto.trend.GetTrendSeriesRequest;
import com.techpulse.proto.trend.GetTrendSeriesResponse;
import com.techpulse.proto.trend.GetTrendSummaryRequest;
import com.techpulse.proto.trend.GetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendDataPoint;
import com.techpulse.proto.trend.TrendServiceGrpc;
import com.techpulse.proto.trend.TrendSummary;
import io.grpc.stub.StreamObserver;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@GrpcService
public class TrendServiceImpl extends TrendServiceGrpc.TrendServiceImplBase {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public TrendServiceImpl(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void getTrendSummary(
            GetTrendSummaryRequest request,
            StreamObserver<GetTrendSummaryResponse> responseObserver) {
        String entityId = request.getEntityId();
        MapSqlParameterSource params = new MapSqlParameterSource("entityId", entityId);

        String sql =
                """
                SELECT ts.growth_score, ts.momentum_score, ts.breakout_score,
                       COALESCE(t.quality_score, 0.0) AS freshness_score,
                       ts.last_updated
                FROM trend_summary ts
                JOIN technology t ON t.id = ts.tech_id
                WHERE ts.tech_id = :entityId
                """;

        TrendSummary.Builder builder = TrendSummary.newBuilder().setEntityId(entityId);
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    builder.setGrowthScore(rs.getFloat("growth_score"))
                            .setMomentumScore(rs.getFloat("momentum_score"))
                            .setBreakoutScore(rs.getFloat("breakout_score"))
                            .setFreshnessScore(rs.getFloat("freshness_score"));
                    Timestamp ts = rs.getTimestamp("last_updated");
                    if (ts != null) {
                        Instant instant = ts.toInstant();
                        builder.setGeneratedAt(
                                com.google.protobuf.Timestamp.newBuilder()
                                        .setSeconds(instant.getEpochSecond())
                                        .setNanos(instant.getNano())
                                        .build());
                    }
                });

        responseObserver.onNext(
                GetTrendSummaryResponse.newBuilder().setSummary(builder.build()).build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchGetTrendSummary(
            BatchGetTrendSummaryRequest request,
            StreamObserver<BatchGetTrendSummaryResponse> responseObserver) {
        List<String> entityIds = request.getEntityIdsList();
        if (entityIds.isEmpty()) {
            responseObserver.onNext(BatchGetTrendSummaryResponse.newBuilder().build());
            responseObserver.onCompleted();
            return;
        }

        MapSqlParameterSource params = new MapSqlParameterSource("ids", entityIds);

        String sql =
                """
                SELECT ts.tech_id, ts.growth_score, ts.momentum_score, ts.breakout_score,
                       COALESCE(t.quality_score, 0.0) AS freshness_score,
                       ts.last_updated
                FROM trend_summary ts
                JOIN technology t ON t.id = ts.tech_id
                WHERE ts.tech_id IN (:ids)
                """;

        Map<String, TrendSummary> byId = new HashMap<>();
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    String id = rs.getString("tech_id");
                    TrendSummary.Builder builder =
                            TrendSummary.newBuilder()
                                    .setEntityId(id)
                                    .setGrowthScore(rs.getFloat("growth_score"))
                                    .setMomentumScore(rs.getFloat("momentum_score"))
                                    .setBreakoutScore(rs.getFloat("breakout_score"))
                                    .setFreshnessScore(rs.getFloat("freshness_score"));
                    Timestamp ts = rs.getTimestamp("last_updated");
                    if (ts != null) {
                        Instant instant = ts.toInstant();
                        builder.setGeneratedAt(
                                com.google.protobuf.Timestamp.newBuilder()
                                        .setSeconds(instant.getEpochSecond())
                                        .setNanos(instant.getNano())
                                        .build());
                    }
                    byId.put(id, builder.build());
                });

        List<TrendSummary> summaries = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String id : entityIds) {
            TrendSummary ts = byId.get(id);
            if (ts != null) {
                summaries.add(ts);
            } else {
                missing.add(id);
                summaries.add(TrendSummary.newBuilder().setEntityId(id).build());
            }
        }

        responseObserver.onNext(
                BatchGetTrendSummaryResponse.newBuilder()
                        .addAllSummaries(summaries)
                        .addAllMissingIds(missing)
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void getTrendSeries(
            GetTrendSeriesRequest request,
            StreamObserver<GetTrendSeriesResponse> responseObserver) {
        String entityId = request.getEntityId();

        MapSqlParameterSource params =
                new MapSqlParameterSource("entityId", entityId)
                        .addValue(
                                "start",
                                request.hasStartAt()
                                        ? new Timestamp(request.getStartAt().getSeconds() * 1000L)
                                        : null,
                                Types.TIMESTAMP)
                        .addValue(
                                "end",
                                request.hasEndAt()
                                        ? new Timestamp(request.getEndAt().getSeconds() * 1000L)
                                        : null,
                                Types.TIMESTAMP);

        String sql =
                """
                SELECT tm.metric_type, tm.value, tm.timestamp
                FROM trend_metric tm
                WHERE tm.tech_id = :entityId
                  AND (:start IS NULL OR tm.timestamp >= :start)
                  AND (:end IS NULL OR tm.timestamp <= :end)
                ORDER BY tm.timestamp ASC
                """;

        List<TrendDataPoint> series = new ArrayList<>();
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    Timestamp ts = rs.getTimestamp("timestamp");
                    Instant instant = ts != null ? ts.toInstant() : Instant.EPOCH;
                    series.add(
                            TrendDataPoint.newBuilder()
                                    .setTs(
                                            com.google.protobuf.Timestamp.newBuilder()
                                                    .setSeconds(instant.getEpochSecond())
                                                    .setNanos(instant.getNano())
                                                    .build())
                                    .setValue(rs.getFloat("value"))
                                    .setMetricKey(rs.getString("metric_type"))
                                    .build());
                });

        responseObserver.onNext(GetTrendSeriesResponse.newBuilder().addAllSeries(series).build());
        responseObserver.onCompleted();
    }

    @Override
    public void getFreshnessSignals(
            GetFreshnessSignalsRequest request,
            StreamObserver<GetFreshnessSignalsResponse> responseObserver) {
        String entityId = request.getEntityId();
        MapSqlParameterSource params = new MapSqlParameterSource("entityId", entityId);

        String sql =
                """
                SELECT
                    SUM(CASE WHEN tm.metric_type = 'mentions' THEN tm.value ELSE 0 END)::int AS recent_mentions,
                    SUM(CASE WHEN tm.metric_type = 'commits'  THEN tm.value ELSE 0 END)::int AS recent_commits,
                    MAX(tm.timestamp) AS last_updated
                FROM trend_metric tm
                WHERE tm.tech_id = :entityId
                  AND tm.timestamp >= NOW() - INTERVAL '30 days'
                """;

        FreshnessSignal.Builder builder = FreshnessSignal.newBuilder().setEntityId(entityId);
        jdbcTemplate.query(
                sql,
                params,
                rs -> {
                    builder.setRecentMentions(rs.getInt("recent_mentions"))
                            .setRecentCommits(rs.getInt("recent_commits"));
                    Timestamp ts = rs.getTimestamp("last_updated");
                    if (ts != null) {
                        Instant instant = ts.toInstant();
                        builder.setLastUpdatedAt(
                                com.google.protobuf.Timestamp.newBuilder()
                                        .setSeconds(instant.getEpochSecond())
                                        .setNanos(instant.getNano())
                                        .build());
                    }
                });

        responseObserver.onNext(
                GetFreshnessSignalsResponse.newBuilder().setSignal(builder.build()).build());
        responseObserver.onCompleted();
    }
}
