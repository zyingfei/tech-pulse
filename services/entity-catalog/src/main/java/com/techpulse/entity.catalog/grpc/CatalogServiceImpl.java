package com.techpulse.entity.catalog.grpc;

import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import io.grpc.stub.StreamObserver;
import java.util.List;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class CatalogServiceImpl extends CatalogServiceGrpc.CatalogServiceImplBase {

  @Override
  public void searchEntities(
      SearchEntitiesRequest request, StreamObserver<SearchEntitiesResponse> responseObserver) {
    // Mock data matching seed SQL
    List<Entity> mockEntities =
        List.of(
            Entity.newBuilder()
                .setId("java")
                .setName("Java")
                .setCategory("languages")
                .setQualityScore(0.8f)
                .setDescription("High-level, class-based, object-oriented programming language.")
                .build(),
            Entity.newBuilder()
                .setId("python")
                .setName("Python")
                .setCategory("languages")
                .setQualityScore(0.9f)
                .setDescription(
                    "Interpreted high-level programming language for general-purpose programming.")
                .build(),
            Entity.newBuilder()
                .setId("kubernetes")
                .setName("Kubernetes")
                .setCategory("infrastructure")
                .setQualityScore(0.95f)
                .setDescription(
                    "Open-source system for automating deployment, scaling, and management of containerized applications.")
                .build());

    SearchEntitiesResponse response =
        SearchEntitiesResponse.newBuilder()
            .addAllResults(mockEntities)
            .setTotalCount(mockEntities.size())
            .build();

    responseObserver.onNext(response);
    responseObserver.onCompleted();
  }
}
