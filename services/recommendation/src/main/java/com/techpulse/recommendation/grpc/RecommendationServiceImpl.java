package com.techpulse.recommendation.grpc;

import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class RecommendationServiceImpl
    extends RecommendationServiceGrpc.RecommendationServiceImplBase {
  @Override
  public void discoverTechnologies(
      DiscoverTechnologiesRequest request,
      StreamObserver<DiscoverTechnologiesResponse> responseObserver) {
    responseObserver.onNext(DiscoverTechnologiesResponse.newBuilder().build());
    responseObserver.onCompleted();
  }
}
