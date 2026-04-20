package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.AnalyticsEventInput;
import com.techpulse.gateway.generated.types.AnalyticsEventResult;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.streaming.RecordUserEventRequest;
import com.techpulse.proto.streaming.RecordUserEventResponse;
import com.techpulse.proto.streaming.UserEventEnvelope;

@DgsComponent
public class RecordAnalyticsEventDatafetcher {
    private final InternalGrpcClients grpcClients;

    public RecordAnalyticsEventDatafetcher(InternalGrpcClients grpcClients) {
        this.grpcClients = grpcClients;
    }

    @DgsData(
            parentType = DgsConstants.MUTATION_TYPE,
            field = DgsConstants.MUTATION.RecordAnalyticsEvent)
    public AnalyticsEventResult recordAnalyticsEvent(
            @InputArgument("input") AnalyticsEventInput input) {
        UserEventEnvelope.Builder env =
                UserEventEnvelope.newBuilder()
                        .setVisitorId(nullToEmpty(input.getVisitorId()))
                        .setSessionId(nullToEmpty(input.getSessionId()))
                        .setEventType(nullToEmpty(input.getEventType()))
                        .setEntityId(nullToEmpty(input.getEntityId()))
                        .setQuery(nullToEmpty(input.getQuery()))
                        .setOccurredAt(nullToEmpty(input.getOccurredAt()))
                        .setSchemaVersion("v1")
                        .setSource(nullToEmpty(input.getSource()))
                        .setPayloadJson(nullToEmpty(input.getPayloadJson()));
        if (input.getPosition() != null) {
            env.setPosition(input.getPosition());
        }
        RecordUserEventResponse resp =
                grpcClients
                        .getStreamingSignalServiceStub()
                        .recordUserEvent(
                                RecordUserEventRequest.newBuilder().setEvent(env.build()).build());
        AnalyticsEventResult result = new AnalyticsEventResult();
        result.setEventId(resp.getEventId());
        result.setStatus(resp.getStatus());
        return result;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
