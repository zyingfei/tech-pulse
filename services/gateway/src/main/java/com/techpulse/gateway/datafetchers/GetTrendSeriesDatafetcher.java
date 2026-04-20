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
            if (window.get("from") instanceof String fromStr && !fromStr.isEmpty()) {
                Instant fromInstant = Instant.parse(fromStr);
                requestBuilder.setStartAt(
                        Timestamp.newBuilder()
                                .setSeconds(fromInstant.getEpochSecond())
                                .setNanos(fromInstant.getNano())
                                .build());
            }
            if (window.get("to") instanceof String toStr && !toStr.isEmpty()) {
                Instant toInstant = Instant.parse(toStr);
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
                    Instant.ofEpochSecond(ts.getSeconds(), ts.getNanos())
                            .atOffset(ZoneOffset.UTC));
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
}
