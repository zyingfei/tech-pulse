package com.techpulse.recommendation.grpc;

import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.ExplainRankingRequest;
import com.techpulse.proto.recommendation.ExplainRankingResponse;
import com.techpulse.proto.recommendation.RankCandidatesRequest;
import com.techpulse.proto.recommendation.RankCandidatesResponse;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import io.grpc.stub.StreamObserver;
import java.util.Collections;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class RecommendationServiceImpl
    extends RecommendationServiceGrpc.RecommendationServiceImplBase {
  @Override
  public void discoverTechnologies(
      DiscoverTechnologiesRequest request,
      StreamObserver<DiscoverTechnologiesResponse> responseObserver) {
    responseObserver.onNext(
        DiscoverTechnologiesResponse.newBuilder()
            .setRankingPolicyRef(request.getRankingPolicyRef())
            .setModelRef(request.getModelRef())
            .build());
    responseObserver.onCompleted();
  }

  @Override
  public void rankCandidates(
      RankCandidatesRequest request, StreamObserver<RankCandidatesResponse> responseObserver) {
    responseObserver.onNext(
        RankCandidatesResponse.newBuilder()
            .setRankingPolicyRef(request.getRankingPolicyRef())
            .setModelRef(request.getModelRef())
            .build());
    responseObserver.onCompleted();
  }

  @Override
  public void explainRanking(
      ExplainRankingRequest request, StreamObserver<ExplainRankingResponse> responseObserver) {
    responseObserver.onNext(
        ExplainRankingResponse.newBuilder()
            .setExplanation("Ranking is not implemented yet.")
            .addAllEvidenceIds(Collections.emptyList())
            .setPrimaryReasonRef(request.getReasonRef())
            .addAllSupportingReasonRefs(Collections.emptyList())
            .build());
    responseObserver.onCompleted();
  }
}
