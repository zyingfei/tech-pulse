package com.techpulse.gateway.grpc;

import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.insight.InsightServiceGrpc;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import com.techpulse.proto.streaming.StreamingSignalServiceGrpc;
import com.techpulse.proto.trend.TrendServiceGrpc;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.springframework.stereotype.Component;

@Component
public class InternalGrpcClients {
    @GrpcClient("catalog-service")
    private CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;

    @GrpcClient("trend-service")
    private TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub;

    @GrpcClient("graph-service")
    private GraphServiceGrpc.GraphServiceBlockingStub graphServiceStub;

    @GrpcClient("recommendation-service")
    private RecommendationServiceGrpc.RecommendationServiceBlockingStub recommendationServiceStub;

    @GrpcClient("insight-service")
    private InsightServiceGrpc.InsightServiceBlockingStub insightServiceStub;

    @GrpcClient("streaming-signal-service")
    private StreamingSignalServiceGrpc.StreamingSignalServiceBlockingStub
            streamingSignalServiceStub;

    public CatalogServiceGrpc.CatalogServiceBlockingStub getCatalogServiceStub() {
        return catalogServiceStub;
    }

    public TrendServiceGrpc.TrendServiceBlockingStub getTrendServiceStub() {
        return trendServiceStub;
    }

    public GraphServiceGrpc.GraphServiceBlockingStub getGraphServiceStub() {
        return graphServiceStub;
    }

    public RecommendationServiceGrpc.RecommendationServiceBlockingStub
            getRecommendationServiceStub() {
        return recommendationServiceStub;
    }

    public InsightServiceGrpc.InsightServiceBlockingStub getInsightServiceStub() {
        return insightServiceStub;
    }

    public StreamingSignalServiceGrpc.StreamingSignalServiceBlockingStub
            getStreamingSignalServiceStub() {
        return streamingSignalServiceStub;
    }
}
