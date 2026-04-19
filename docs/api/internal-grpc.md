## 9.2 Internal service contracts

### A. Catalog service

```proto
service CatalogService {
  rpc ResolveAlias(ResolveAliasRequest) returns (ResolveAliasResponse);
  rpc GetEntity(GetEntityRequest) returns (EntityResponse);
  rpc BatchGetEntities(BatchGetEntitiesRequest) returns (BatchEntityResponse);
  rpc SearchEntities(SearchEntitiesRequest) returns (SearchEntitiesResponse);
  rpc SemanticNearestNeighbors(SemanticNearestNeighborsRequest) returns (SemanticNearestNeighborsResponse);
}
```

Key messages:
- `canonical_entity_id`
- `canonical_name`
- `aliases`
- `category`
- `quality_score`
- `embedding_version`

### B. Trend service

```proto
service TrendService {
  rpc GetTrendSummary(GetTrendSummaryRequest) returns (GetTrendSummaryResponse);
  rpc BatchGetTrendSummary(BatchGetTrendSummaryRequest) returns (BatchGetTrendSummaryResponse);
  rpc GetTrendSeries(GetTrendSeriesRequest) returns (GetTrendSeriesResponse);
  rpc GetFreshnessSignals(GetFreshnessSignalsRequest) returns (GetFreshnessSignalsResponse);
}
```

Important separation:
- durable trend summaries come from Postgres-backed reads
- freshness/hot counters come from Redis-backed reads

### C. Graph service

```proto
service GraphService {
  rpc GetRelatedTechnologies(GetRelatedTechnologiesRequest) returns (GetRelatedTechnologiesResponse);
  rpc GetGraphSummary(GetGraphSummaryRequest) returns (GetGraphSummaryResponse);
  rpc BatchGetGraphSummary(BatchGetGraphSummaryRequest) returns (BatchGetGraphSummaryResponse);
}
```

### D. Recommendation service

```proto
service RecommendationService {
  rpc DiscoverTechnologies(DiscoverTechnologiesRequest) returns (DiscoverTechnologiesResponse);
  rpc RankCandidates(RankCandidatesRequest) returns (RankCandidatesResponse);
  rpc ExplainRanking(ExplainRankingRequest) returns (ExplainRankingResponse);
}
```

Recommendation:
- `DiscoverTechnologies` remains product-facing internal orchestration endpoint.
- `RankCandidates` is useful for testing and offline replay.
- `ExplainRanking` can be separate or delegated to `insight-service`.

### E. Insight service

```proto
service InsightService {
  rpc ExplainRecommendation(ExplainRecommendationRequest) returns (ExplainRecommendationResponse);
}
```

Constraint:
- Request must include already-selected entity IDs and evidence context.
- Service must not request ranking mutations.

### F. Streaming signal service

This service is event-driven first, not request-first.

```proto
service StreamingSignalService {
  // Ops/debug methods
  rpc GetConsumerStatus(GetConsumerStatusRequest) returns (GetConsumerStatusResponse);
  rpc ReplayTopicWindow(ReplayTopicWindowRequest) returns (ReplayTopicWindowResponse);

  // Product feedback input
  rpc RecordUserEvent(RecordUserEventRequest) returns (RecordUserEventResponse);
}
```

#### RecordUserEvent

Accepts first-party behavior events from the gateway/frontend analytics path. Events are appended to raw/event storage and can update hot/session/profile projections. This path must not mutate canonical entity truth directly.

`UserEventEnvelope` fields: `visitor_id`, `session_id`, `event_type` (string ref, not enum), `entity_id`, `query`, `position`, `source`, `occurred_at`, `schema_version`, `payload_json`.

`GetConsumerStatus` and `ReplayTopicWindow` are ops/debug methods. `RecordUserEvent` is the product feedback input.

---

