package com.techpulse.insight.grpc;

import com.techpulse.proto.insight.ExplainRecommendationRequest;
import com.techpulse.proto.insight.ExplainRecommendationResponse;
import com.techpulse.proto.insight.InsightServiceGrpc;
import io.grpc.stub.StreamObserver;
import java.util.Map;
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
            .putAllMetadata(
                Map.of(
                    "entity_id", request.getEntityId(),
                    "visitor_id", request.getVisitorId(),
                    "context", request.getContext()))
            .setPrimaryReasonRef(request.getReasonRef())
            .addAllSupportingReasonRefs(request.getEvidenceReasonRefsList())
            .setRankingPolicyRef(request.getRankingPolicyRef())
            .setModelRef(request.getModelRef())
            .build());
    responseObserver.onCompleted();
  }
}
