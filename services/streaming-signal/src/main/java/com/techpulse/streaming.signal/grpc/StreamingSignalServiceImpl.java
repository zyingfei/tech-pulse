package com.techpulse.streaming.signal.grpc;

import com.techpulse.proto.streaming.ConsumerStatus;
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
        ConsumerStatus status =
                ConsumerStatus.newBuilder()
                        .setConsumerId(request.getConsumerId())
                        .setConsumerGroup(request.getConsumerGroup())
                        .setStatusKey("running")
                        .setLag(0)
                        .build();
        responseObserver.onNext(GetConsumerStatusResponse.newBuilder().setStatus(status).build());
        responseObserver.onCompleted();
    }

    @Override
    public void replayTopicWindow(
            ReplayTopicWindowRequest request,
            StreamObserver<ReplayTopicWindowResponse> responseObserver) {
        responseObserver.onNext(
                ReplayTopicWindowResponse.newBuilder()
                        .setJobId("mock-replay-" + request.getTopic())
                        .setStatusKey("queued")
                        .build());
        responseObserver.onCompleted();
    }
}
