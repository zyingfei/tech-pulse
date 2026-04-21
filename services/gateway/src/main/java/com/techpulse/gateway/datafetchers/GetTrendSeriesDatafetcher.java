package com.techpulse.gateway.datafetchers;

import com.google.protobuf.Timestamp;
import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.TrendPoint;
import com.techpulse.gateway.generated.types.TrendSeriesResult;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.trend.GetTrendSeriesRequest;
import com.techpulse.proto.trend.GetTrendSeriesResponse;
import com.techpulse.proto.trend.TrendDataPoint;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class GetTrendSeriesDatafetcher {

    private final InternalGrpcClients grpcClients;
    private final RequestContextFactory contextFactory;

    @Autowired
    public GetTrendSeriesDatafetcher(
            InternalGrpcClients grpcClients, RequestContextFactory contextFactory) {
        this.grpcClients = grpcClients;
        this.contextFactory = contextFactory;
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.GetTrendSeries)
    public TrendSeriesResult getTrendSeries(
            @InputArgument("entityId") String entityId,
            @InputArgument("window") Map<String, Object> window) {

        RequestContext context = contextFactory.create();

        GetTrendSeriesRequest.Builder requestBuilder =
                GetTrendSeriesRequest.newBuilder()
                        .setEntityId(entityId != null ? entityId : "")
                        .setContext(context);

        if (window != null) {
            Instant fromInstant = toInstant(window.get("from"));
            if (fromInstant != null) {
                requestBuilder.setStartAt(
                        Timestamp.newBuilder()
                                .setSeconds(fromInstant.getEpochSecond())
                                .setNanos(fromInstant.getNano())
                                .build());
            }
            Instant toInstant = toInstant(window.get("to"));
            if (toInstant != null) {
                requestBuilder.setEndAt(
                        Timestamp.newBuilder()
                                .setSeconds(toInstant.getEpochSecond())
                                .setNanos(toInstant.getNano())
                                .build());
            }
            if (window.get("granularity") instanceof String granularity && !granularity.isEmpty()) {
                requestBuilder.setGranularityKey(granularity);
            }
        }

        GetTrendSeriesResponse response =
                grpcClients.getTrendServiceStub().getTrendSeries(requestBuilder.build());

        List<TrendPoint> points = new ArrayList<>();
        for (TrendDataPoint dataPoint : response.getSeriesList()) {
            TrendPoint point = new TrendPoint();
            com.google.protobuf.Timestamp ts = dataPoint.getTs();
            point.setTs(
                    Instant.ofEpochSecond(ts.getSeconds(), ts.getNanos()).atOffset(ZoneOffset.UTC));
            point.setValue(dataPoint.getValue());
            point.setMetricKey(dataPoint.getMetricKey());
            points.add(point);
        }

        TrendSeriesResult result = new TrendSeriesResult();
        result.setEntityId(entityId);
        result.setPoints(points);
        result.setSchemaVersion(contextFactory.schemaVersion());
        return result;
    }

    // DateTimeScalar returns Instant; fall back to OffsetDateTime (extended scalars) or String
    // (tests).
    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) return instant;
        if (value instanceof OffsetDateTime odt) return odt.toInstant();
        if (value instanceof String s && !s.isEmpty()) return Instant.parse(s);
        return null;
    }
}
