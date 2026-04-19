> Source date: 2026-04-19

# TechPulse — Control Plane, Data Plane, and Refined API Spec

## 1. Purpose

This draft reframes TechPulse into a cleaner **control-plane / data-plane** architecture so the project reads more like a deliberate production design rather than a collection of services. The goal is to preserve the homelab-friendly MVP shape while making the design legible to reviewers who expect platform thinking, separation of concerns, and operational maturity.

The key positioning is:

- **Data plane** = serves user traffic, search, recommendations, and live updates.
- **Control plane** = governs metadata, models, policies, configs, quality gates, backfills, and rollout state.
- **Hot path stays deterministic**.
- **LLM stays out of ranking/scoring** and acts only as a controlled explanation/orchestration layer.
- **Batch + stream** both exist, but their responsibilities are clearly separated.

---

## 2. Architectural Principles

### 2.1 Design goals

1. **Show production-grade separation of concerns**
   - Request serving should not own ingestion, training, feature recomputation, or policy rollout.

2. **Stay realistic for a homelab MVP**
   - Prefer fewer systems.
   - Reuse Postgres, Redis, Redpanda, Meilisearch, and a Python pipeline.
   - Avoid introducing heavy infra unless it materially improves the architecture story.

3. **Make the online path deterministic and inspectable**
   - Search, retrieval, candidate generation, ranking, and policy application should be reproducible and debuggable.

4. **Keep internal service contracts explicit**
   - GraphQL at the edge for product ergonomics.
   - gRPC internally for typed contracts and lower-latency service fan-out.

5. **Treat models, configs, and pipelines as governed artifacts**
   - Features, weights, schema versions, model versions, and index versions belong to the control plane.

---

## 3. High-Level Split

## 3.1 Data Plane

The data plane handles user-facing and near-real-time execution.

Responsibilities:

- GraphQL request handling
- Search and retrieval
- Entity resolution during serving
- Candidate generation
- Ranking
- Trend lookup
- Graph neighborhood lookup
- Low-latency explanation assembly
- Streaming event consumption for hot freshness signals
- Cache-backed serving and bounded-failure behavior

Primary characteristics:

- Latency-sensitive
- Read-heavy
- Deterministic
- Guarded with rate limits, circuit breakers, local caches, and fallbacks

## 3.2 Control Plane

The control plane governs what the data plane serves and how it behaves.

Responsibilities:

- Entity ingestion and dedup policy
- Taxonomy and canonical metadata management
- Feature definitions and feature computation jobs
- Model training, model packaging, and model promotion
- Search index build/publish lifecycle
- Embedding build/publish lifecycle
- Backfills and recomputation orchestration
- Quality gates and evaluation reports
- Runtime config publication
- Schema and API evolution policy
- Operational controls and rollout state

Primary characteristics:

- Write-oriented
- Operator/pipeline-facing
- Versioned and auditable
- Eventually consistent with the data plane

---

## 4. Refined Service Topology

## 4.1 Data-plane services

### A. API Gateway / BFF
**Suggested name:** `gateway-service`

Responsibilities:
- Public GraphQL API
- Request auth/session integration
- Fan-out orchestration across internal services
- Response composition
- Request-level caching where safe
- Per-request tracing and latency budgets

Notes:
- This is the only public service for the MVP.
- Keep business logic thin here; orchestration only.

### B. Catalog Serving Service
**Suggested name:** `catalog-service`

Responsibilities:
- Canonical entity read API
- Alias resolution
- Entity detail fetch
- Search document hydration
- Semantic retrieval helpers

Data dependencies:
- Postgres
- Meilisearch
- PGVector in Postgres

### C. Trend Serving Service
**Suggested name:** `trend-service`

Responsibilities:
- Historical trend series
- Trend summary lookup
- Breakout / momentum / freshness features read path
- Live freshness merge from Redis

Data dependencies:
- Postgres for durable trend tables
- Redis for hot rolling counters and freshness deltas

### D. Recommendation Serving Service
**Suggested name:** `recommendation-service`

Responsibilities:
- Candidate generation
- Rank feature assembly
- Heuristic ranker in MVP
- Learned ranker later via ONNX Runtime
- Ranking debug output

Data dependencies:
- Postgres / PGVector
- Redis for hot features
- Optional local Caffeine caches

### E. Graph Serving Service
**Suggested name:** `graph-service`

Responsibilities:
- Related technologies
- Dependency neighborhood lookup
- Bridge/community metadata lookup
- Graph-based candidate enrichment

Data dependencies:
- Postgres materialized graph tables

### F. Insight / Explanation Service
**Suggested name:** `insight-service`

Responsibilities:
- Produce structured explanations for already-ranked items
- Call internal tool endpoints for entity/trend/graph context
- Enforce LLM budget, rate limit, and fallback templates

Important:
- This service is **not** allowed to rank or reorder results.
- It explains decisions; it does not make them.

### G. Streaming Signal Service
**Suggested name:** `streaming-signal-service`

Responsibilities:
- Consume GitHub / HN / package / user interaction topics
- Resolve incoming records to canonical entity IDs
- Update short-window Redis counters
- Publish normalized derived events if needed

Data dependencies:
- Redpanda
- Redis
- Catalog service lookup with Caffeine local cache

## 4.2 Control-plane services

### H. Pipeline Orchestrator
**Suggested name:** `pipeline-control`

Responsibilities:
- Trigger/schedule batch flows
- Backfills
- Retry policy
- Run metadata
- Pipeline observability

Implementation note:
- Prefect is appropriate here for MVP.

### I. Metadata / Governance Service
**Suggested name:** `metadata-control-service`

Responsibilities:
- Canonical entity revision history
- Taxonomy/category governance
- Alias policy configuration
- Entity merge/split audit trail
- Manual overrides

Why it matters:
- This gives the system a true control-plane story instead of burying governance inside ETL scripts.

### J. Feature / Model Registry Service
**Suggested name:** `ranking-control-service`

Responsibilities:
- Feature set version registry
- Ranking policy versioning
- Model artifact metadata
- Active model pointer
- Promotion and rollback metadata
- Offline evaluation result storage

For MVP:
- This can be implemented as tables plus an admin API, not a full separate platform.

### K. Index Publish Controller
**Suggested name:** `index-control-service`

Responsibilities:
- Meilisearch index version lifecycle
- Embedding snapshot lifecycle
- Cutover state between old/new indexes
- Rebuild status and consistency checks

For MVP:
- Can be merged into `pipeline-control` if you want fewer services.

### L. Admin / Ops API
**Suggested name:** `ops-service`

Responsibilities:
- Health summaries
- Active config visibility
- Trigger backfill
- Trigger reindex
- Promote ranking config/model
- Read audit events

For MVP:
- Internal-only, authenticated, not public.

---

## 5. Data Plane Detailed Design

## 5.1 Online request flow

### Query: `discoverTechnologies`

1. Client calls GraphQL gateway.
2. Gateway validates request and attaches trace context.
3. Gateway requests:
   - search/entity retrieval from `catalog-service`
   - trend summaries from `trend-service`
   - graph enrichments from `graph-service`
4. `recommendation-service` assembles candidates:
   - lexical candidates
   - semantic candidates
   - popularity/trend candidates
   - graph-neighbor candidates
5. `recommendation-service` computes ranking features.
6. Ranker applies:
   - MVP = weighted deterministic ensemble
   - later = ONNX Runtime model
7. Gateway optionally asks `insight-service` for structured explanations.
8. Response returns ranked items with debug-safe metadata.

## 5.2 Online ranking stages

### Stage 1: Candidate generation
Sources:
- Search matches from Meilisearch
- Semantic nearest neighbors from PGVector
- Trend-based top movers
- Graph-adjacent technologies
- Optional user-profile affinity candidates

### Stage 2: Coarse filtering
Rules:
- Deduplicate candidates by canonical entity ID
- Filter by lifecycle / quality score / category constraints
- Drop low-confidence aliases

### Stage 3: Feature assembly
Feature groups:
- lexical relevance
- semantic similarity
- trend momentum
- breakout score
- discussion velocity
- freshness delta
- graph centrality / bridge score
- optional profile affinity

### Stage 4: Final ranking
MVP approach:
- weighted linear-style ensemble with explicit weights in config
- interpretable and easy to defend in interviews

Later approach:
- XGBoost ranker exported to ONNX
- same feature schema, same feature order contract

## 5.3 Streaming path

Streaming events are not allowed to mutate durable canonical truth directly in the online path.

They may only:
- increment short-window counters
- publish normalized events
- enrich freshness-related features
- feed later durable compaction into batch tables

This prevents the stream processor from becoming an ungoverned source of truth.

## 5.4 Data-plane storage map

### Postgres
Use for:
- canonical entities
- aliases
- categories/taxonomy
- durable trend aggregates
- graph edges/materialized graph features
- ranking features snapshot tables
- model/config metadata tables

### PGVector
Use for:
- entity embeddings
- semantic nearest-neighbor retrieval

### Redis
Use for:
- hot counters by 1h / 6h / 24h windows
- request/session-derived freshness state
- distributed rate limiter state if needed
- small ephemeral serving caches

### Meilisearch
Use for:
- search-as-you-type
- typo-tolerant lexical retrieval
- curated searchable entity documents

### Redpanda
Use for:
- source event ingestion
- normalized platform events
- user interaction events
- optional internal derived event topics

---

## 6. Control Plane Detailed Design

## 6.1 Core control-plane domains

### A. Entity governance
Artifacts:
- canonical entity record
- aliases
- merge/split history
- confidence scores
- source provenance

Workflows:
- ingest raw sources
- dedup with Splink + RapidFuzz
- apply manual overrides
- publish canonical entity snapshot version

### B. Feature governance
Artifacts:
- feature definitions
- SQL / batch job sources
- feature schema version
- offline validation results

Workflows:
- compute features in batch
- validate null/variance/range expectations
- publish feature snapshot version

### C. Model governance
Artifacts:
- model artifact version
- training dataset version
- feature schema version
- offline metrics
- promotion decision

Workflows:
- train model
- export ONNX
- validate parity against Python scorer
- publish active model pointer
- allow rollback

### D. Index governance
Artifacts:
- search index version
- embedding snapshot version
- build timestamps
- document counts
- consistency checks

Workflows:
- rebuild offline
- validate counts/checksums
- switch active read alias/pointer

### E. Runtime config governance
Artifacts:
- ranking weights
- feature flags
- thresholds
- fallback policies
- LLM budgets

Workflows:
- edit config
- validate schema
- publish version
- services reload safely

## 6.2 Control-plane consistency model

Recommended model:
- **Data plane is eventually consistent with the control plane**.
- Publishing is versioned.
- Active pointers determine what is currently served.

Examples:
- `active_entity_snapshot_version`
- `active_feature_snapshot_version`
- `active_search_index_version`
- `active_model_version`
- `active_ranking_policy_version`

This gives you a clean rollout story without needing a heavyweight control framework.

## 6.3 Control-plane artifacts

Suggested versioned artifacts:

- `entity_snapshot`
- `feature_snapshot`
- `embedding_snapshot`
- `search_index_build`
- `ranking_policy`
- `model_registry_entry`
- `pipeline_run`
- `quality_gate_result`

---

## 7. Recommended Service Boundaries for MVP

To keep the MVP manageable, do **not** physically split every control-plane concern into its own deployable service yet.

### Recommended MVP packaging

#### Deploy separately
- `gateway-service`
- `catalog-service`
- `trend-service`
- `recommendation-service`
- `streaming-signal-service`
- `insight-service`
- Python pipeline runtime

#### Keep logical-only for now, not separate deployables
- metadata governance
- model registry
- index publish controller
- ops/admin API

Implement these as:
- internal schemas/tables in Postgres
- admin endpoints in one internal `ops-service` or inside `catalog-service` + `recommendation-service`

This keeps the story platform-like without exploding the service count.

---

## 8. Refined External API Spec

## 8.1 Public API style

Public API should remain **GraphQL** because the product is read-heavy, aggregation-heavy, and likely to evolve.

Design guidance:
- Keep queries product-oriented, not service-oriented.
- Avoid exposing raw internal feature schemas by default.
- Include optional debug fields gated behind internal auth.

## 8.2 GraphQL schema draft

```graphql
type Query {
  searchEntities(input: SearchEntitiesInput!): SearchEntitiesResult!
  getEntity(id: ID!): Entity
  discoverTechnologies(input: DiscoverTechnologiesInput!): RecommendationResult!
  getTrendSeries(entityId: ID!, window: TrendWindowInput!): TrendSeries!
  getRelatedTechnologies(entityId: ID!, first: Int = 10): RelatedTechnologyConnection!
  getExplanation(input: ExplanationInput!): ExplanationResult!
}

input SearchEntitiesInput {
  query: String!
  limit: Int = 10
  includeSemantic: Boolean = true
  categories: [String!]
}

input DiscoverTechnologiesInput {
  query: String
  entityIds: [ID!]
  userContext: UserContextInput
  limit: Int = 20
  explain: Boolean = false
  debug: Boolean = false
}

input UserContextInput {
  sessionId: String
  recentSearches: [String!]
  recentEntityIds: [ID!]
  preferredCategories: [String!]
}

input TrendWindowInput {
  from: DateTime!
  to: DateTime!
  granularity: TrendGranularity!
}

input ExplanationInput {
  entityId: ID!
  recommendationContext: RecommendationContextInput!
}

input RecommendationContextInput {
  query: String
  comparedEntityIds: [ID!]
}

type SearchEntitiesResult {
  items: [EntitySearchHit!]!
}

type EntitySearchHit {
  entity: Entity!
  lexicalScore: Float
  semanticScore: Float
  matchedAliases: [String!]
}

type RecommendationResult {
  items: [RecommendedTechnology!]!
  metadata: RecommendationMetadata!
}

type RecommendedTechnology {
  entity: Entity!
  score: Float!
  rank: Int!
  reasonCodes: [String!]!
  explanation: StructuredExplanation
  debug: RankingDebugInfo
}

type RecommendationMetadata {
  requestId: ID!
  rankingPolicyVersion: String!
  modelVersion: String
  generatedAt: DateTime!
}

type Entity {
  id: ID!
  canonicalName: String!
  aliases: [String!]!
  category: String
  description: String
  homepageUrl: String
  repositoryUrl: String
  trendSummary: TrendSummary
  graphSummary: GraphSummary
}

type TrendSummary {
  breakoutScore: Float
  momentumScore: Float
  freshnessScore: Float
  discussionVelocity: Float
}

type GraphSummary {
  pagerank: Float
  bridgeScore: Float
  communityId: String
  relatedCount: Int
}

type TrendSeries {
  entityId: ID!
  points: [TrendPoint!]!
}

type TrendPoint {
  ts: DateTime!
  value: Float!
}

type RelatedTechnologyConnection {
  items: [RelatedTechnology!]!
}

type RelatedTechnology {
  entity: Entity!
  relationType: String!
  strength: Float!
}

type StructuredExplanation {
  summary: String!
  bullets: [String!]!
  evidence: [ExplanationEvidence!]!
}

type ExplanationEvidence {
  type: String!
  key: String!
  value: String!
}

type RankingDebugInfo {
  candidateSource: [String!]!
  featureValues: [FeatureValue!]!
  scoreBreakdown: [ScoreComponent!]!
}

type FeatureValue {
  name: String!
  value: Float!
}

type ScoreComponent {
  name: String!
  weight: Float!
  contribution: Float!
}
```

## 8.3 GraphQL API comments

### What changed from a naive MVP API

1. `discoverTechnologies` is the core product API.
2. Debug info is explicit and optional.
3. Explanation is separate from ranking semantics.
4. Metadata carries ranking policy/model version for observability.
5. The API exposes business objects, not internal microservice DTOs.

---

## 9. Refined Internal API Spec

## 9.1 Internal API style

Use **gRPC** for internal service contracts.

Why:
- typed contracts
- better fan-out ergonomics
- predictable performance
- clear separation from public schema evolution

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

Optional ops/debug gRPC:

```proto
service StreamingSignalService {
  rpc GetConsumerStatus(GetConsumerStatusRequest) returns (GetConsumerStatusResponse);
  rpc ReplayTopicWindow(ReplayTopicWindowRequest) returns (ReplayTopicWindowResponse);
}
```

---

## 10. Control-Plane Admin API Draft

This can be REST for MVP because it is operator-facing and not latency-sensitive.

Base path: `/internal/admin`

## 10.1 Entity governance

### Publish canonical entity snapshot
`POST /internal/admin/entity-snapshots`

Request:
```json
{
  "sourceRunId": "pipe_2026_04_17_001",
  "notes": "weekly rebuild with updated alias merge policy"
}
```

Response:
```json
{
  "snapshotVersion": "entity_snapshot_v42",
  "status": "PUBLISHED"
}
```

### Get current active entity snapshot
`GET /internal/admin/entity-snapshots/active`

## 10.2 Feature governance

### Publish feature snapshot
`POST /internal/admin/feature-snapshots`

Request:
```json
{
  "sourceRunId": "pipe_2026_04_17_001",
  "featureSchemaVersion": "rank_features_v3"
}
```

## 10.3 Search index governance

### Trigger reindex
`POST /internal/admin/search-index-builds`

Request:
```json
{
  "entitySnapshotVersion": "entity_snapshot_v42"
}
```

### Promote search index
`POST /internal/admin/search-index-builds/{buildId}/promote`

## 10.4 Model governance

### Register model artifact
`POST /internal/admin/models`

Request:
```json
{
  "modelType": "xgboost_ranker",
  "artifactUri": "s3://models/techpulse/ranker_v7.onnx",
  "featureSchemaVersion": "rank_features_v3",
  "offlineMetrics": {
    "ndcgAt10": 0.71,
    "mapAt10": 0.43
  }
}
```

### Promote model
`POST /internal/admin/models/{modelId}/promote`

### Roll back model
`POST /internal/admin/models/{modelId}/rollback`

## 10.5 Ranking policy governance

### Publish ranking policy
`POST /internal/admin/ranking-policies`

Request:
```json
{
  "policyName": "default-prod",
  "weights": {
    "lexical": 0.30,
    "semantic": 0.20,
    "momentum": 0.15,
    "breakout": 0.10,
    "freshness": 0.10,
    "graph": 0.10,
    "profileAffinity": 0.05
  }
}
```

### Activate policy
`POST /internal/admin/ranking-policies/{policyId}/activate`

## 10.6 Pipeline control

### Trigger pipeline run
`POST /internal/admin/pipelines/{pipelineName}/runs`

### Get pipeline run status
`GET /internal/admin/pipelines/runs/{runId}`

### Trigger backfill
`POST /internal/admin/backfills`

Request:
```json
{
  "job": "recompute_trend_features",
  "from": "2025-01-01T00:00:00Z",
  "to": "2026-04-01T00:00:00Z"
}
```

---

## 11. Request / Event / Artifact Boundaries

## 11.1 What is allowed on the request path

Allowed:
- reads
- deterministic ranking
- low-latency cache updates if purely ephemeral
- structured explanation generation after ranking

Not allowed:
- training
- schema mutation
- canonical entity merge/split decisions
- reindexing
- durable feature recomputation
- publishing new active versions

## 11.2 What is allowed on the streaming path

Allowed:
- event normalization
- counter increments
- derived event publishing
- short-window freshness computation

Not allowed:
- authoritative canonical metadata mutation without control-plane publication

## 11.3 What is allowed on the control plane

Allowed:
- publish versions
- manage quality gates
- approve config/model/index changes
- trigger backfills
- edit taxonomy and overrides

---

## 12. Observability Model

## 12.1 Data-plane metrics

Gateway:
- request count
- p50/p95/p99 latency
- upstream fan-out latency
- error rate by resolver

Recommendation service:
- candidate set size by source
- rank latency
- feature assembly latency
- cache hit rate
- active ranking policy version
- active model version

Streaming signal service:
- consumer lag
- events/sec by topic
- entity resolution hit rate
- Redis write latency

Insight service:
- explanation latency
- LLM token usage
- fallback rate
- rate-limit trips
- circuit-open count

## 12.2 Control-plane metrics

Pipeline:
- run duration
- success/failure rate
- row counts
- feature null-rate checks
- dedup precision/recall proxy metrics

Model governance:
- offline metric history
- active model age
- rollback count

Index governance:
- build duration
- document count mismatch
- publish failure count

---

## 13. Suggested Data Contracts and Versioning Rules

### 13.1 Versioning rules

All mutable governed artifacts should have explicit versions:
- entity snapshot version
- feature schema version
- feature snapshot version
- embedding version
- search index version
- model version
- ranking policy version

### 13.2 Compatibility rules

1. A model may only be promoted if its required feature schema version is active or compatible.
2. A search index build must declare the entity snapshot version it was built from.
3. Trend feature snapshots must declare the pipeline run ID and source range.
4. Debug responses should always emit ranking policy version and model version.

---

## 14. MVP Scope Recommendation

## 14.1 Keep for MVP

- GraphQL gateway
- gRPC internal contracts
- Catalog / Trend / Recommendation / Streaming / Insight services
- Postgres + PGVector
- Redis
- Meilisearch
- Redpanda
- Python batch pipeline with Prefect
- ONNX as a later milestone
- Admin endpoints for config/model/index/pipeline control

## 14.2 Defer

- dedicated feature store
- Flink/Spark streaming jobs
- dedicated vector DB
- separate control-plane deployables for every governance domain
- multi-region concerns
- online learning loop

---

## 15. Best Framing for Interview / Pitch

You can describe the system like this:

> TechPulse is a recommendation platform with an intentionally separated control plane and data plane. The data plane serves deterministic search, retrieval, ranking, and live freshness updates with low latency. The control plane governs entity resolution, feature computation, model promotion, index publication, and ranking policy rollout. For MVP realism, I keep the physical deployment lean, but the logical boundaries are already designed like a production platform.

That framing makes the architecture sound much more deliberate and senior.

---

## 16. Recommended Next Refactor in the Repo

If you want the repo/docs to reflect this more clearly, the next doc split should be:

1. `docs/architecture/overview.md`
2. `docs/architecture/data-plane.md`
3. `docs/architecture/control-plane.md`
4. `docs/api/public-graphql.md`
5. `docs/api/internal-grpc.md`
6. `docs/api/admin-control-api.md`
7. `docs/operations/versioning-and-rollouts.md`

This will make the project read like a platform design rather than a feature list.

---

## 17. Strong Recommendation

For the MVP pitch, I would present the system as:

- **One public GraphQL gateway**
- **Four core online domain services**: catalog, trend, recommendation, insight
- **One stream processor**: streaming-signal-service
- **One batch/runtime control domain**: pipeline + admin controls
- **Logical control plane implemented mostly as governed tables and admin APIs at first**

That gives you the cleanest balance between:
- architectural maturity
- operational realism
- interview readability
- homelab feasibility

---

## 18. Next Iteration Options

Best next follow-up drafts:

1. **protobuf definitions** for the internal services
2. **OpenAPI spec** for the admin/control endpoints
3. **ERD / schema draft** for entity snapshots, feature snapshots, models, and ranking policies
4. **sequence diagrams** for `discoverTechnologies` and streaming freshness update flow
5. **deployment diagram** showing Cloudflare + gateway + services + data stores

