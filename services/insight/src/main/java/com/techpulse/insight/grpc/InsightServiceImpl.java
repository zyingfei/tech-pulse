package com.techpulse.insight.grpc;

import com.techpulse.proto.insight.ExplainRecommendationRequest;
import com.techpulse.proto.insight.ExplainRecommendationResponse;
import com.techpulse.proto.insight.InsightServiceGrpc;
import com.techpulse.proto.insight.StructuredExplanation;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class InsightServiceImpl extends InsightServiceGrpc.InsightServiceImplBase {
    @Override
    public void explainRecommendation(
            ExplainRecommendationRequest request,
            StreamObserver<ExplainRecommendationResponse> responseObserver) {
        StructuredExplanation explanation =
                StructuredExplanation.newBuilder()
                        .setSummary("Mock insight for " + request.getEntityId())
                        .setPrimaryReasonRef(request.getReasonRef())
                        .addAllSupportingReasonRefs(request.getEvidenceReasonRefsList())
                        .build();
        responseObserver.onNext(
                ExplainRecommendationResponse.newBuilder()
                        .setExplanation(explanation)
                        .putMetadataTags("entity_id", request.getEntityId())
                        .build());
        responseObserver.onCompleted();
    }
}
