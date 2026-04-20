package com.techpulse.insight.grpc;

import com.techpulse.proto.insight.BatchExplainRecommendationRequest;
import com.techpulse.proto.insight.BatchExplainRecommendationResponse;
import com.techpulse.proto.insight.ExplainRecommendationRequest;
import com.techpulse.proto.insight.ExplainRecommendationResponse;
import com.techpulse.proto.insight.ExplainRankingRequest;
import com.techpulse.proto.insight.ExplainRankingResponse;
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
        responseObserver.onNext(
                ExplainRecommendationResponse.newBuilder()
                        .setExplanation(buildExplanation(request))
                        .putMetadataTags("entity_id", request.getEntityId())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchExplainRecommendation(
            BatchExplainRecommendationRequest request,
            StreamObserver<BatchExplainRecommendationResponse> responseObserver) {
        BatchExplainRecommendationResponse.Builder response =
                BatchExplainRecommendationResponse.newBuilder();
        for (ExplainRecommendationRequest item : request.getItemsList()) {
            response.putExplanations(item.getEntityId(), buildExplanation(item));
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

    private static StructuredExplanation buildExplanation(ExplainRecommendationRequest request) {
        return StructuredExplanation.newBuilder()
                .setSummary("Insight for " + request.getEntityId())
                .setPrimaryReasonRef(request.getReasonRef())
                .addAllSupportingReasonRefs(request.getEvidenceReasonRefsList())
                .build();
    }
}
