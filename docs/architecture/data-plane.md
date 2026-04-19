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

## 4.1 Data-plane services

### A. API Gateway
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
- Frontend analytics event intake (`RecordUserEvent` gRPC)
- Visitor/session identity propagation
- Raw user event append to event storage
- Session/profile projection update from behavior events
- Feedback-aware recommendation feature enrichment

Data dependencies:
- Redpanda
- Redis
- Catalog service lookup with Caffeine local cache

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

Streaming events are not allowed to mutate durable canonical entity truth directly.

They may:
- append raw behavior/source events to event storage
- increment short-window counters
- publish normalized derived events
- enrich freshness-related features
- update session/profile projections
- feed later durable compaction into batch/control-plane tables

This prevents the stream processor from becoming an ungoverned source of truth for canonical entities.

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

### Session/Profile Projection

Use Postgres or Redis for:
- recent searches
- recent clicked/viewed entities
- recent dismissed/saved entities when available
- session interest vector or topic/source affinity
- profile freshness metadata

Session/profile projections may be updated from streaming behavior events. They are derived state — canonical entity truth remains governed by batch/control-plane stores.

---
