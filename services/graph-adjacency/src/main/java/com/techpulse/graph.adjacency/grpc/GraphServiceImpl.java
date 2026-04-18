package com.techpulse.graph.adjacency.grpc;

import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class GraphServiceImpl extends GraphServiceGrpc.GraphServiceImplBase {
  @Override
  public void getRelatedTechnologies(
      GetRelatedTechnologiesRequest request,
      StreamObserver<GetRelatedTechnologiesResponse> responseObserver) {
    responseObserver.onNext(GetRelatedTechnologiesResponse.newBuilder().build());
    responseObserver.onCompleted();
  }
}
