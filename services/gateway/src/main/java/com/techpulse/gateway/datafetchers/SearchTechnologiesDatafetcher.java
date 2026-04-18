package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class SearchTechnologiesDatafetcher {
  private final InternalGrpcClients grpcClients;
  private final CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;

  @Autowired
  public SearchTechnologiesDatafetcher(InternalGrpcClients grpcClients) {
    this.grpcClients = grpcClients;
    this.catalogServiceStub = null;
  }

  SearchTechnologiesDatafetcher(CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub) {
    this.grpcClients = null;
    this.catalogServiceStub = catalogServiceStub;
  }

  @DgsData(parentType = "Query", field = "searchTechnologies")
  public TechnologySearchResult searchTechnologies(
      @InputArgument("query") String query,
      @InputArgument("limit") Integer limit) {
    int effectiveLimit = (limit != null) ? limit : 10;
    SearchEntitiesRequest request =
        SearchEntitiesRequest.newBuilder().setQuery(query).setLimit(effectiveLimit).build();

    CatalogServiceGrpc.CatalogServiceBlockingStub stub =
        grpcClients != null ? grpcClients.getCatalogServiceStub() : catalogServiceStub;
    SearchEntitiesResponse response = stub.searchEntities(request);

    List<TechnologyHit> hits =
        response.getResultsList().stream()
            .map(
                entity -> {
                  TechnologyHit hit = new TechnologyHit();
                  Technology tech = new Technology();
                  tech.setId(entity.getId());
                  tech.setName(entity.getName());
                  tech.setCanonicalName(
                      entity.getCanonicalName().isEmpty() ? entity.getName() : entity.getCanonicalName());
                  tech.setAliasesList(entity.getAliasesList());
                  tech.setCategory(entity.getCategory());
                  tech.setMaturity(entity.getMaturity());
                  tech.setQualityScore(entity.getQualityScore());
                  tech.setDescription(entity.getDescription());
                  hit.setTechnology(tech);
                  hit.setLexicalScore(0.5f); // TODO: from catalog response
                  hit.setSemanticScore(0.5f); // TODO: from catalog response
                  hit.setMatchedAliasesList(entity.getAliasesList());
                  return hit;
                })
            .collect(Collectors.toList());

    TechnologySearchResult result = new TechnologySearchResult();
    result.setItems(hits);
    result.setTotalCount(response.getTotalCount());
    result.setSchemaVersion(new SchemaVersion("v1", "v1", "default"));
    return result;
  }

  public static class TechnologySearchResult {
    private List<TechnologyHit> items;
    private Integer totalCount;
    private SchemaVersion schemaVersion;

    public List<TechnologyHit> getItems() {
      return items;
    }

    public void setItems(List<TechnologyHit> items) {
      this.items = items;
    }

    public Integer getTotalCount() {
      return totalCount;
    }

    public void setTotalCount(Integer totalCount) {
      this.totalCount = totalCount;
    }

    public SchemaVersion getSchemaVersion() {
      return schemaVersion;
    }

    public void setSchemaVersion(SchemaVersion schemaVersion) {
      this.schemaVersion = schemaVersion;
    }
  }

  public static class TechnologyHit {
    private Technology technology;
    private Float lexicalScore;
    private Float semanticScore;
    private List<String> matchedAliases;

    public Technology getTechnology() {
      return technology;
    }

    public void setTechnology(Technology technology) {
      this.technology = technology;
    }

    public Float getLexicalScore() {
      return lexicalScore;
    }

    public void setLexicalScore(Float lexicalScore) {
      this.lexicalScore = lexicalScore;
    }

    public Float getSemanticScore() {
      return semanticScore;
    }

    public void setSemanticScore(Float semanticScore) {
      this.semanticScore = semanticScore;
    }

    public List<String> getMatchedAliases() {
      return matchedAliases;
    }

    public void setMatchedAliasesList(List<String> matchedAliases) {
      this.matchedAliases = matchedAliases;
    }
  }

  public static class Technology {
    private String id;
    private String name;
    private String canonicalName;
    private List<String> aliases;
    private String category;
    private String maturity;
    private String description;
    private String homepageUrl;
    private String repositoryUrl;
    private Float qualityScore;
    private TrendSummary trendSummary;
    private GraphSummary graphSummary;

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

    public String getCanonicalName() {
      return canonicalName;
    }

    public void setCanonicalName(String canonicalName) {
      this.canonicalName = canonicalName;
    }

    public List<String> getAliases() {
      return aliases;
    }

    public void setAliasesList(List<String> aliases) {
      this.aliases = aliases;
    }

    public String getCategory() {
      return category;
    }

    public void setCategory(String category) {
      this.category = category;
    }

    public String getMaturity() {
      return maturity;
    }

    public void setMaturity(String maturity) {
      this.maturity = maturity;
    }

    public String getDescription() {
      return description;
    }

    public void setDescription(String description) {
      this.description = description;
    }

    public String getHomepageUrl() {
      return homepageUrl;
    }

    public void setHomepageUrl(String homepageUrl) {
      this.homepageUrl = homepageUrl;
    }

    public String getRepositoryUrl() {
      return repositoryUrl;
    }

    public void setRepositoryUrl(String repositoryUrl) {
      this.repositoryUrl = repositoryUrl;
    }

    public Float getQualityScore() {
      return qualityScore;
    }

    public void setQualityScore(Float qualityScore) {
      this.qualityScore = qualityScore;
    }

    public TrendSummary getTrendSummary() {
      return trendSummary;
    }

    public void setTrendSummary(TrendSummary trendSummary) {
      this.trendSummary = trendSummary;
    }

    public GraphSummary getGraphSummary() {
      return graphSummary;
    }

    public void setGraphSummary(GraphSummary graphSummary) {
      this.graphSummary = graphSummary;
    }
  }

  public static class TrendSummary {
    private Float breakoutScore;
    private Float momentumScore;
    private Float freshnessScore;
    private Float growthScore;

    public Float getBreakoutScore() {
      return breakoutScore;
    }

    public void setBreakoutScore(Float breakoutScore) {
      this.breakoutScore = breakoutScore;
    }

    public Float getMomentumScore() {
      return momentumScore;
    }

    public void setMomentumScore(Float momentumScore) {
      this.momentumScore = momentumScore;
    }

    public Float getFreshnessScore() {
      return freshnessScore;
    }

    public void setFreshnessScore(Float freshnessScore) {
      this.freshnessScore = freshnessScore;
    }

    public Float getGrowthScore() {
      return growthScore;
    }

    public void setGrowthScore(Float growthScore) {
      this.growthScore = growthScore;
    }
  }

  public static class GraphSummary {
    private Float pagerank;
    private Float bridgeScore;
    private String communityId;
    private Integer relatedCount;

    public Float getPagerank() {
      return pagerank;
    }

    public void setPagerank(Float pagerank) {
      this.pagerank = pagerank;
    }

    public Float getBridgeScore() {
      return bridgeScore;
    }

    public void setBridgeScore(Float bridgeScore) {
      this.bridgeScore = bridgeScore;
    }

    public String getCommunityId() {
      return communityId;
    }

    public void setCommunityId(String communityId) {
      this.communityId = communityId;
    }

    public Integer getRelatedCount() {
      return relatedCount;
    }

    public void setRelatedCount(Integer relatedCount) {
      this.relatedCount = relatedCount;
    }
  }

  public static class SchemaVersion {
    private String version;
    private String activeFeatureSet;
    private String activeTaxonomyVersion;

    public SchemaVersion(String version, String activeFeatureSet, String activeTaxonomyVersion) {
      this.version = version;
      this.activeFeatureSet = activeFeatureSet;
      this.activeTaxonomyVersion = activeTaxonomyVersion;
    }

    public String getVersion() {
      return version;
    }

    public String getActiveFeatureSet() {
      return activeFeatureSet;
    }

    public String getActiveTaxonomyVersion() {
      return activeTaxonomyVersion;
    }
  }
}
