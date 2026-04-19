# 9.2 Internal service contracts

> **Status:** MVP-aligned draft (WIP). Authoritative source is the `.proto`
> files in [proto/src/main/proto/techpulse/](../../proto/src/main/proto/techpulse/).
> This doc is a narrative summary — when the two disagree, the proto wins.

## Conventions

All read-path RPCs follow these rules:

1. **Opaque registry refs, not product enums.** Taxonomy, relation, reason,
   feature, policy, and model values are carried as `{key, version_id}` refs
   defined in [`registry.proto`](../../proto/src/main/proto/techpulse/registry.proto).
   Raw string variants are deprecated and will be removed once consumers
   migrate.
2. **Shared context envelope.** Every request carries a
   `techpulse.common.RequestContext` (request_id, visitor_id, session_id,
   active policy/feature/model/taxonomy pointers, debug flag). Every response
   echoes a `techpulse.common.ResponseMetadata` with the pointers that were
   actually used.
3. **Cursor pagination.** `PageRequest.page_token` / `PageResponse.next_page_token`.
   Offset pagination is deprecated.
4. **Absolute timestamps.** `google.protobuf.Timestamp` everywhere. String
   timestamps are deprecated.
5. **Batch-first.** Every unary read has a `BatchGet*` variant.

## A. Catalog service

```proto
service CatalogService {
  rpc ResolveAlias(ResolveAliasRequest) returns (ResolveAliasResponse);
  rpc GetEntity(GetEntityRequest) returns (EntityResponse);
  rpc BatchGetEntities(BatchGetEntitiesRequest) returns (BatchEntityResponse);
  rpc SearchEntities(SearchEntitiesRequest) returns (SearchEntitiesResponse);
  rpc SemanticNearestNeighbors(SemanticNearestNeighborsRequest) returns (SemanticNearestNeighborsResponse);
}
```

Entity shape (MVP):

- `id`, `canonical_name`, `aliases`, `description`, `quality_score`
- `category_ref`, `maturity_ref`, `embedding_version_ref` (taxonomy)
- `homepage_url`, `repository_url`
- `created_at`, `updated_at`

Deprecated on `Entity`: `name`, `category`, `maturity`, `embedding_version` string duplicates.

`SearchEntitiesRequest` now accepts `category_refs`, `maturity_refs`,
`include_semantic`, `include_lexical`, and `PageRequest`. Results are
`SearchHit { entity, lexical_score, semantic_score, matched_aliases }`.

## B. Trend service

```proto
service TrendService {
  rpc GetTrendSummary(...);
  rpc BatchGetTrendSummary(...);
  rpc GetTrendSeries(...);
  rpc BatchGetTrendSeries(...);
  rpc GetFreshnessSignals(...);
  rpc BatchGetFreshnessSignals(...);
}
```

Separation:

- **Durable** summaries / series → Postgres-backed, versioned by
  `feature_set_ref` + `scoring_policy_ref` + `model_ref`.
- **Freshness** counters → Redis-backed, rolling window, not policy-versioned.

`GetTrendSeriesRequest.granularity_key` is an opaque registry key (e.g.,
`"hour"`, `"day"`). Metric selection uses `metric_keys`.

## C. Graph service

```proto
service GraphService {
  rpc GetRelatedTechnologies(...);
  rpc GetGraphSummary(...);
  rpc BatchGetGraphSummary(...);
}
```

`Adjacency.relation_ref` is the authoritative relation field;
`relation_type` string is deprecated. `GraphSummary` now exposes
`pagerank`, `bridge_score`, `community_id`, `related_count` to back
the GraphQL `GraphSummary` type directly.

## D. Recommendation service

```proto
service RecommendationService {
  rpc DiscoverTechnologies(...);
  rpc RankCandidates(...);
  rpc ExplainRanking(...) [deprecated];  // migrated to InsightService
}
```

`Recommendation` carries:

- `entity_id`, `score`, `rank`
- `reason_refs` (repeated `ReasonRef`)
- `feature_values` with `{feature_ref, value, weight, contribution}`
- `ranking_policy_ref`, `model_ref` (per-item, overrides response metadata)

Deprecated: `reason` string, `feature_scores` map, singular `reason_ref`.

`DiscoverTechnologiesRequest` adds `seed_entity_ids`, `intent_mode_key`
(learn/compare/evaluate/monitor), and moves `visitor_id`/`session_id` onto
`RequestContext`.

## E. Insight service

```proto
service InsightService {
  rpc ExplainRecommendation(...);
  rpc BatchExplainRecommendation(...);
  rpc ExplainRanking(...);  // migrated from RecommendationService
}
```

Request invariants:

- MUST carry `evidence_entity_ids` and evidence context.
- MUST NOT request ranking mutations.

Responses return `StructuredExplanation { summary, bullets, evidence[],
primary_reason_ref, supporting_reason_refs }` — shape matches the public
GraphQL `StructuredExplanation` type.

## F. Streaming signal service

Event-driven first. gRPC surface is ops/debug only — not on any user read
path.

```proto
service StreamingSignalService {
  rpc GetConsumerStatus(...);
  rpc ListConsumers(...);
  rpc ReplayTopicWindow(...);
  rpc GetReplayJobStatus(...);

  // Product feedback input
  rpc RecordUserEvent(...);
}
```

Status values are opaque keys (`"running" | "paused" | "error" | "stopped"`)
rather than enums, consistent with the no-product-enum rule.

`RecordUserEvent` accepts first-party behavior events from the gateway/frontend analytics path. Events are appended to raw/event storage; this path must not mutate canonical entity truth directly.

`UserEventEnvelope` fields: `visitor_id`, `session_id`, `event_type` (string ref, not enum), `entity_id`, `query`, `position`, `source`, `occurred_at`, `schema_version`, `payload_json`.

---

## Deprecation removal plan

Removals are blocked on consumers migrating off deprecated string fields.
Tracked in beads — see `bd search "proto deprecated"` for the active list.
