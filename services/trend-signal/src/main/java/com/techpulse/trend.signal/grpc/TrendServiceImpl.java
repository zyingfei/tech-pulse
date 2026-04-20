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
import com.techpulse.proto.trend.TrendServiceGrpc;
import com.techpulse.proto.trend.TrendSummary;
import io.grpc.stub.StreamObserver;
import java.util.List;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class TrendServiceImpl extends TrendServiceGrpc.TrendServiceImplBase {
    @Override
    public void getTrendSummary(
            GetTrendSummaryRequest request,
            StreamObserver<GetTrendSummaryResponse> responseObserver) {
        TrendSummary mockSummary =
                TrendSummary.newBuilder()
                        .setEntityId(request.getEntityId())
                        .setGrowthScore(0.5f)
                        .setMomentumScore(0.6f)
                        .setBreakoutScore(0.1f)
                        .build();
        responseObserver.onNext(
                GetTrendSummaryResponse.newBuilder().setSummary(mockSummary).build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchGetTrendSummary(
            BatchGetTrendSummaryRequest request,
            StreamObserver<BatchGetTrendSummaryResponse> responseObserver) {
        List<TrendSummary> summaries =
                request.getEntityIdsList().stream()
                        .map(
                                entityId ->
                                        TrendSummary.newBuilder()
                                                .setEntityId(entityId)
                                                .setGrowthScore(0.5f)
                                                .setMomentumScore(0.6f)
                                                .setBreakoutScore(0.1f)
                                                .setTimestamp("1970-01-01T00:00:00Z")
                                                .build())
                        .toList();
        responseObserver.onNext(
                BatchGetTrendSummaryResponse.newBuilder().addAllSummaries(summaries).build());
        responseObserver.onCompleted();
    }

    @Override
    public void getTrendSeries(
            GetTrendSeriesRequest request,
            StreamObserver<GetTrendSeriesResponse> responseObserver) {
        responseObserver.onNext(GetTrendSeriesResponse.newBuilder().build());
        responseObserver.onCompleted();
    }

    @Override
    public void getFreshnessSignals(
            GetFreshnessSignalsRequest request,
            StreamObserver<GetFreshnessSignalsResponse> responseObserver) {
        FreshnessSignal signal =
                FreshnessSignal.newBuilder()
                        .setEntityId(request.getEntityId())
                        .setRecentMentions(0)
                        .setRecentCommits(0)
                        .setLastUpdated("1970-01-01T00:00:00Z")
                        .build();
        responseObserver.onNext(GetFreshnessSignalsResponse.newBuilder().setSignal(signal).build());
        responseObserver.onCompleted();
    }
}
