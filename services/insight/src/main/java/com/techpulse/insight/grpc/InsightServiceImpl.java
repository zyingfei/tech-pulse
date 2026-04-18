package com.techpulse.insight.grpc;

import com.techpulse.proto.insight.ExplainRecommendationRequest;
import com.techpulse.proto.insight.ExplainRecommendationResponse;
import com.techpulse.proto.insight.InsightServiceGrpc;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class InsightServiceImpl extends InsightServiceGrpc.InsightServiceImplBase {
  @Override
  public void explainRecommendation(
      ExplainRecommendationRequest request,
      StreamObserver<ExplainRecommendationResponse> responseObserver) {
    responseObserver.onNext(
        ExplainRecommendationResponse.newBuilder()
            .setExplanation("Mock insight for " + request.getEntityId())
            .build());
    responseObserver.onCompleted();
  }
}
