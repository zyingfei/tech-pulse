package com.techpulse.trend.signal.grpc;

import com.techpulse.proto.trend.GetTrendSummaryRequest;
import com.techpulse.proto.trend.GetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import com.techpulse.proto.trend.TrendSummary;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class TrendServiceImpl extends TrendServiceGrpc.TrendServiceImplBase {
  @Override
  public void getTrendSummary(
      GetTrendSummaryRequest request, StreamObserver<GetTrendSummaryResponse> responseObserver) {
    TrendSummary mockSummary =
        TrendSummary.newBuilder()
            .setEntityId(request.getEntityId())
            .setGrowthScore(0.5f)
            .setMomentumScore(0.6f)
            .setBreakoutScore(0.1f)
            .build();
    responseObserver.onNext(GetTrendSummaryResponse.newBuilder().setSummary(mockSummary).build());
    responseObserver.onCompleted();
  }
}
