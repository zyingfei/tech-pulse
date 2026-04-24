package com.techpulse.streaming.signal.grpc;

import com.techpulse.proto.streaming.ConsumerStatus;
import com.techpulse.proto.streaming.GetConsumerStatusRequest;
import com.techpulse.proto.streaming.GetConsumerStatusResponse;
import com.techpulse.proto.streaming.GetReplayJobStatusRequest;
import com.techpulse.proto.streaming.GetReplayJobStatusResponse;
import com.techpulse.proto.streaming.ListConsumersRequest;
import com.techpulse.proto.streaming.ListConsumersResponse;
import com.techpulse.proto.streaming.RecordUserEventRequest;
import com.techpulse.proto.streaming.RecordUserEventResponse;
import com.techpulse.proto.streaming.ReplayTopicWindowRequest;
import com.techpulse.proto.streaming.ReplayTopicWindowResponse;
import com.techpulse.proto.streaming.StreamingSignalServiceGrpc;
import com.techpulse.proto.streaming.UserEventEnvelope;
import com.techpulse.streaming.signal.kafka.UserEventPublisher;
import io.grpc.stub.StreamObserver;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import net.devh.boot.grpc.server.service.GrpcService;

@GrpcService
public class StreamingSignalServiceImpl
        extends StreamingSignalServiceGrpc.StreamingSignalServiceImplBase {

    private final UserEventPublisher publisher;
    private final ObservationRegistry observationRegistry;

    public StreamingSignalServiceImpl(
            UserEventPublisher publisher, ObservationRegistry observationRegistry) {
        this.publisher = publisher;
        this.observationRegistry = observationRegistry;
    }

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
    public void listConsumers(
            ListConsumersRequest request, StreamObserver<ListConsumersResponse> responseObserver) {
        responseObserver.onNext(ListConsumersResponse.newBuilder().build());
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

    @Override
    public void getReplayJobStatus(
            GetReplayJobStatusRequest request,
            StreamObserver<GetReplayJobStatusResponse> responseObserver) {
        responseObserver.onNext(
                GetReplayJobStatusResponse.newBuilder()
                        .setJobId(request.getJobId())
                        .setStatusKey("unknown")
                        .build());
        responseObserver.onCompleted();
    }

    @Override
    public void recordUserEvent(
            RecordUserEventRequest request,
            StreamObserver<RecordUserEventResponse> responseObserver) {
        UserEventEnvelope envelope = request.getEvent();
        Observation obs =
                Observation.createNotStarted(
                                "techpulse.streaming.record_user_event", observationRegistry)
                        .lowCardinalityKeyValue(
                                "tp.event_type", safeLowCard(envelope.getEventType()))
                        .lowCardinalityKeyValue("tp.surface", safeLowCard(envelope.getSource()));
        obs.start();
        try (Observation.Scope ignored = obs.openScope()) {
            String eventId = publisher.publish(envelope);
            responseObserver.onNext(
                    RecordUserEventResponse.newBuilder()
                            .setEventId(eventId)
                            .setStatus("accepted")
                            .build());
            responseObserver.onCompleted();
        } catch (RuntimeException e) {
            obs.error(e);
            throw e;
        } finally {
            obs.stop();
        }
    }

    // Keep span / spanmetrics cardinality bounded even if upstream sends
    // junk event_type / source strings.
    private static String safeLowCard(String s) {
        if (s == null || s.isBlank()) {
            return "unknown";
        }
        return s.length() > 32 ? s.substring(0, 32) : s;
    }
}
