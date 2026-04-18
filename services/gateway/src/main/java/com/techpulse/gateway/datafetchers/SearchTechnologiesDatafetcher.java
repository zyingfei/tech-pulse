package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import java.util.List;
import java.util.stream.Collectors;
import net.devh.boot.grpc.client.inject.GrpcClient;

@DgsComponent
public class SearchTechnologiesDatafetcher {

  @GrpcClient("catalog-service")
  private CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;

  @DgsData(parentType = "Query", field = "searchTechnologies")
  public List<Technology> searchTechnologies(@InputArgument String query) {
    SearchEntitiesRequest request = SearchEntitiesRequest.newBuilder().setQuery(query).build();

    SearchEntitiesResponse response = catalogServiceStub.searchEntities(request);

    return response.getResultsList().stream()
        .map(
            entity -> {
              Technology tech = new Technology();
              tech.setId(entity.getId());
              tech.setName(entity.getName());
              tech.setCategory(entity.getCategory());
              tech.setQualityScore(entity.getQualityScore());
              tech.setDescription(entity.getDescription());
              return tech;
            })
        .collect(Collectors.toList());
  }

  public static class Technology {
    private String id;
    private String name;
    private String category;
    private Float qualityScore;
    private String description;

    // Getters and Setters
    public String getId() {
      return id;
    }

    public void setId(String id) {
      this.id = id;
    }

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    public String getCategory() {
      return category;
    }

    public void setCategory(String category) {
      this.category = category;
    }

    public Float getQualityScore() {
      return qualityScore;
    }

    public void setQualityScore(Float qualityScore) {
      this.qualityScore = qualityScore;
    }

    public String getDescription() {
      return description;
    }

    public void setDescription(String description) {
      this.description = description;
    }
  }
}
