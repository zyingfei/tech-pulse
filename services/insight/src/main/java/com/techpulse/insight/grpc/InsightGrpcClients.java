package com.techpulse.insight.grpc;

import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.trend.TrendServiceGrpc;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.springframework.stereotype.Component;

@Component
public class InsightGrpcClients {
    @GrpcClient("catalog-service")
    private CatalogServiceGrpc.CatalogServiceBlockingStub catalogStub;

    @GrpcClient("trend-service")
    private TrendServiceGrpc.TrendServiceBlockingStub trendStub;

    @GrpcClient("graph-service")
    private GraphServiceGrpc.GraphServiceBlockingStub graphStub;

    public CatalogServiceGrpc.CatalogServiceBlockingStub catalog() {
        return catalogStub;
    }

    public TrendServiceGrpc.TrendServiceBlockingStub trend() {
        return trendStub;
    }

    public GraphServiceGrpc.GraphServiceBlockingStub graph() {
        return graphStub;
    }
}
