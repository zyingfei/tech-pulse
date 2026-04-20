package com.techpulse.graph.adjacency.grpc;

import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GetGraphSummaryRequest;
import com.techpulse.proto.graph.GetGraphSummaryResponse;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.graph.GraphSummary;
import io.grpc.stub.StreamObserver;
import java.util.List;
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

    @Override
    public void getGraphSummary(
            GetGraphSummaryRequest request,
            StreamObserver<GetGraphSummaryResponse> responseObserver) {
        responseObserver.onNext(
                GetGraphSummaryResponse.newBuilder()
                        .setSummary(
                                GraphSummary.newBuilder()
                                        .setEntityId(request.getEntityId())
                                        .setCentralityScore(0.0f)
                                        .build())
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void batchGetGraphSummary(
            BatchGetGraphSummaryRequest request,
            StreamObserver<BatchGetGraphSummaryResponse> responseObserver) {
        List<GraphSummary> summaries =
                request.getEntityIdsList().stream()
                        .map(
                                entityId ->
                                        GraphSummary.newBuilder()
                                                .setEntityId(entityId)
                                                .setCentralityScore(0.0f)
                                                .build())
                        .toList();
        responseObserver.onNext(
                BatchGetGraphSummaryResponse.newBuilder().addAllSummaries(summaries).build());
        responseObserver.onCompleted();
    }
}
