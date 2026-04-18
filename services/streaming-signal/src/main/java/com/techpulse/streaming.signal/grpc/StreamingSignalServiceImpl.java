package com.techpulse.streaming.signal.grpc;

import com.techpulse.proto.streaming.GetConsumerStatusRequest;
import com.techpulse.proto.streaming.GetConsumerStatusResponse;
import com.techpulse.proto.streaming.ReplayTopicWindowRequest;
import com.techpulse.proto.streaming.ReplayTopicWindowResponse;
import com.techpulse.proto.streaming.StreamingSignalServiceGrpc;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class StreamingSignalServiceImpl
    extends StreamingSignalServiceGrpc.StreamingSignalServiceImplBase {
  @Override
  public void getConsumerStatus(
      GetConsumerStatusRequest request,
      StreamObserver<GetConsumerStatusResponse> responseObserver) {
    responseObserver.onNext(
        GetConsumerStatusResponse.newBuilder().setStatus("ACTIVE").setLag(0).build());
    responseObserver.onCompleted();
  }

  @Override
  public void replayTopicWindow(
      ReplayTopicWindowRequest request,
      StreamObserver<ReplayTopicWindowResponse> responseObserver) {
    responseObserver.onNext(
        ReplayTopicWindowResponse.newBuilder()
            .setJobId("mock-replay-" + request.getTopic())
            .setStatus("QUEUED")
            .build());
    responseObserver.onCompleted();
  }
}
