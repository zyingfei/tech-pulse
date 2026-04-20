package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsQuery;

@DgsComponent
public class HealthDatafetcher {

    @DgsQuery
    public String healthCheck() {
        return "UP";
    }
}
