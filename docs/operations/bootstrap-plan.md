# TechPulse — MVP Bootstrap Plan

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-17
> **Related:** [PRD](../architecture/prd.md) · [Technical Spec](../architecture/system-architecture.md)

---

## Overview

This document is the **actionable build plan** that bootstraps every component of TechPulse from zero to a working local demo. Each milestone produces a **stand-alone deliverable** that can be demoed, evaluated, and course-corrected before the next begins.

**Planning approach:** Milestone-based, not calendar-based. Each milestone has clear done criteria. Move to the next when the current one ships, not when a date arrives. Adjust scope based on what you learn.

---

## Milestone 0: Foundation & Paved Road

> **Deliverable:** Mono-repo skeleton with shared starter, infra running, minimal UI shell, and "hello world" across all service slots.

### 0.1 Repository Structure (Java OSS Project)

```
techpulse/
├── README.md
├── LICENSE
├── CONTRIBUTING.md
├── .github/
│   └── workflows/              # CI (when ready)
├── .editorconfig
├── settings.gradle.kts
├── build.gradle.kts            # root build with shared config
├── gradle/
│   └── libs.versions.toml      # version catalog
│
├── docs/
│   ├── README.md
│   ├── architecture/
│   │   ├── prd.md
│   │   ├── system-architecture.md
│   │   ├── data-plane.md
│   │   ├── control-plane.md
│   │   └── deployment.mermaid
│   │   └── seq-discoverTechnologies.mermaid
│   │   └── seq-stream-freshness.mermaid
│   ├── api/
│   │   ├── public-graphql.md
│   │   ├── internal-grpc.md
│   │   └── admin-control-api.md
│   └── operations/
│       └── bootstrap-plan.md
│
├── proto/                      # shared .proto definitions
│   └── techpulse/
│       ├── catalog.proto
│       ├── trend.proto
│       ├── recommendation.proto
│       ├── graph.proto
│       └── insight.proto
│
├── techpulse-starter/          # shared Spring Boot starter
│   └── src/main/java/...
│
├── services/
│   ├── gateway/                # GraphQL Gateway (DGS)
│   ├── entity-catalog/         # Entity Catalog Service
│   ├── trend-signal/           # Trend Signal Service
│   ├── recommendation/         # Recommendation Service
│   ├── graph-adjacency/        # Graph/Adjacency Service
│   ├── insight/                # Insight/Explanation Service (Spring AI)
│   └── streaming-signal/       # Streaming Signal Service
│
├── pipeline/                   # Python batch ETL
│   ├── pyproject.toml
│   ├── src/
│   └── tests/
│
├── frontend/                   # Web UI (Vite + React + TypeScript)
│   ├── package.json
│   ├── src/
│   └── functions/              # Optional local dev hooks
│
├── deploy/
│   ├── docker-compose.yml      # full local dev stack
│   ├── docker-compose.infra.yml # infra only
│   └── k3s/                    # Kubernetes manifests (later)
│
└── data/
    ├── raw/                    # downloaded snapshots (gitignored)
    ├── curated/                # filtered parquet (gitignored)
    └── seeds/                  # manual entity seed lists (committed)
```

### 0.2 Shared Starter Module (`techpulse-starter`)

| Concern | What to wire |
|---------|-------------|
| gRPC server/client | `grpc-spring-boot-starter` with interceptors for tracing + auth |
| Tracing | OpenTelemetry auto-instrumentation (`opentelemetry-javaagent`) |
| Metrics | Micrometer + Prometheus endpoint |
| Health | Spring Actuator (readiness + liveness) |
| Logging | Structured JSON via `logback-json-classic` with trace/span correlation |
| Rate Limiting | **Bucket4j** (`bucket4j-spring-boot-starter`) — not hand-rolled |
| Resiliency | **Resilience4j** (`resilience4j-spring-boot3`) — circuit breakers, retries, bulkheads |
| Caching | **Caffeine** for local cache; **Spring Data Redis** for distributed |
| Config | Environment-based with `application.yml` defaults |
| Docker | Multi-stage Dockerfile template (build → runtime) |

### 0.3 Infrastructure Compose

```yaml
# deploy/docker-compose.infra.yml
services:
  postgres:
    image: pgvector/pgvector:pg16
    ports: ["5432:5432"]
  redis:
    image: redis:7-alpine
    ports: ["6379:6379"]
  redpanda:
    image: redpandadata/redpanda
    ports: ["9092:9092"]
  meilisearch:
    image: getmeili/meilisearch
    ports: ["7700:7700"]
  prometheus:
    image: prom/prometheus
    ports: ["9090:9090"]
  grafana:
    image: grafana/grafana
    ports: ["3000:3000"]
```

### 0.4 Database Schema Bootstrap

- Flyway for each service's owned tables
- Seed schema: `technology`, `technology_alias`, `category`, `trend_metric`, `trend_summary`, `tech_adjacency`
- PGVector extension: `CREATE EXTENSION vector;`
- 10 hand-curated seed technologies with aliases and fake trend data for integration testing

### 0.5 Service Skeletons (All 7 Services)

| Service | M0 Scope |
|---------|----------|
| **Gateway** | DGS setup, `healthCheck` query, gRPC channel stubs |
| **Entity Catalog** | `SearchEntities` returning hardcoded test data |
| **Trend Signal** | `GetTrendSummary` returning hardcoded test data |
| **Recommendation** | `GetRecommendations` returning catalog passthrough |
| **Graph/Adjacency** | `GetAdjacent` returning empty |
| **Insight** | `ExplainRecommendation` returning template string |
| **Streaming Signal** | Redpanda consumer skeleton, no processing |

### 0.6 Frontend Shell (Bootstrap Early)

Minimal but functional UI from day one — enables analytics event capture and API shape validation.

| Component | Scope |
|-----------|-------|
| App shell | Vite + React + TypeScript |
| Search bar | Generated GraphQL client for `searchTechnologies` |
| Results list | Renders schema-backed technology cards |
| Detail page | Technology profile stub |
| Analytics events | Console logs for `search`, `click`, `view` events |
| Visitor identity | First-party cookie (`tp_vid`) — anonymous UUID |
| Session tracking | Session cookie (`tp_sid`) — 30-min timeout |
| Gateway link | Direct GraphQL endpoint via `VITE_GRAPHQL_ENDPOINT`; dev mock fallback only if needed |

**Why bootstrap early:** Analytics events start flowing immediately. If the event pipeline breaks or the schema is wrong, we find out before building personalization on top of it.

### M0 Done Criteria

- [ ] `./gradlew build` passes for all modules
- [ ] `docker compose up` starts infra + all services
- [ ] GraphQL Playground at `localhost:8080/graphiql` returns health check
- [ ] Frontend shell loads and search bar calls the GraphQL API through the generated GraphQL client
- [ ] Analytics events fire on search/click (logged to console; Redpanda ingestion wired in M1 or M3)
- [ ] Prometheus scrapes all services; Grafana dashboard shows UP status
- [ ] README has setup instructions and `make dev` or equivalent

---

## Milestone 1: Data Ingestion & Entity Catalog

> **Deliverable:** Raw-first data foundation with 500+ real technology entities. Source records preserved under `data/raw/`. Curated canonical entities and embeddings derived under `data/curated/`. Entities searchable via GraphQL and visible in the UI.

### 1.1 Batch Pipeline (`pipeline/`)

**Key dependencies** (use existing libs, not hand-rolled):
- `datasets` (HuggingFace) for downloading snapshots
- `SPARQLWrapper` for Wikidata queries
- `polars` for data transforms (not pandas — faster, lazy eval)
- `splink` + `rapidfuzz` for entity resolution / dedup
- `sentence-transformers` for embedding generation
- `scipy` + `scikit-learn` for trend feature computation
- `prefect` for pipeline orchestration (retry, logging, DAG viz)

| Step | Source → Output | Key Library |
|------|----------------|-------------|
| **Ingest GitHub** | HuggingFace dataset → `data/raw/github/...` | `datasets` |
| **Ingest Wikidata** | SPARQL query → `data/raw/wikidata/...` | `SPARQLWrapper` |
| **Ingest SO Survey** | CSV parsing (5yr) → `data/raw/so_survey/...` | `polars` |
| **Ingest HN** | HN dataset → `data/raw/hn/...` | `datasets` / `polars` |
| **Ingest PyPI** | Download stats → `data/raw/pypi/...` | `polars` |
| **Ingest Deps.dev** | API/dump → `data/raw/deps_dev/...` | `httpx` + `polars` |
| **Entity resolution** | `data/raw/` → `data/curated/entity_snapshot.parquet` | `splink` + `rapidfuzz` |
| **Embedding generation** | Curated entities → PGVector | `sentence-transformers` |
| **Feature generation** | `data/curated/` → `data/curated/recommendation_features.parquet` | `scipy.stats.zscore`, `sklearn.linear_model` |
| **Trend inflection** | Change-point detection on time-series | `ruptures` (PELT algorithm) |
| **Load to Postgres** | Curated parquet → serving projections | `psycopg` + `polars` |

### 1.2 Entity Resolution Quality Gate

Entity resolution is the highest-risk task. Don't proceed to M2 until:

- [ ] Precision > 80% on 200 manually-checked alias pairs
- [ ] No obvious duplicates in top-200 entities
- [ ] Category assignment makes sense for spot-checked entities
- [ ] Iterate as needed — this is not a one-pass task

### 1.3 Catalog Service — Real Implementation

- `SearchEntities` backed by **Meilisearch** (`meilisearch-java` SDK) — instant, typo-tolerant
- Sync entities from Postgres → Meilisearch index on pipeline load
- `GetEntity` with eager-loaded aliases, category, trend summary
- `ResolveAlias` — alias → canonical lookup (Postgres)
- Semantic search via PGVector cosine similarity for embedding-based queries

### 1.4 Trend Service — Batch Features

- Load computed features → `trend_metric` + `trend_summary` tables
- `GetTrendSummary` returns precomputed growth, momentum, breakout
- `GetTrendSeries` returns time-series for charting
- Redis cache for top-200 trend summaries

### 1.5 Frontend Integration

- Search results show real entities from the catalog
- Technology detail page shows real trend data
- Analytics events fire on search/click/view (already wired in M0 — stored in M1 or designed as event sink for M3)

### M1 Done Criteria

- [ ] `searchTechnologies("kubernetes")` returns real entity with trend data via GraphQL
- [ ] ≥ 500 canonical technologies with aliases resolved
- [ ] Entity resolution precision > 80% (quality gate passed)
- [ ] Batch ingestion preserves raw source artifacts under `data/raw/<source>/...`
- [ ] Curated canonical artifacts written under `data/curated/`
- [ ] `entity_snapshot` is treated as a derived canonical projection, not the only source of truth
- [ ] Pipeline summary prints per-source row counts, artifact paths, and output sizes
- [ ] Embeddings generated and stored in PGVector
- [ ] Trend features computed for all entities with sufficient data
- [ ] Frontend shows real search results and tech detail pages
- [ ] Analytics event sink design documented (Redpanda ingestion owned by M3 if not wired here)

---

## Milestone 2: Recommendation Engine

> **Deliverable:** Deterministic multi-stage recommendation pipeline — candidate generation, heuristic ranking, debug trace, minimal session feedback signal — returning ranked results via GraphQL. ONNX/learned ranker is deferred to M5.

### 2.1 Candidate Generation

| Strategy | Implementation |
|----------|---------------|
| Popularity top-N | SQL query ordered by star count, download count |
| Category co-occurrence | Entities sharing category with query entity |
| Semantic similarity | PGVector `ORDER BY embedding <=> query_embedding LIMIT 50` |
| Growth filter | `WHERE breakout_score > 1.5 OR growth_1y > 0.2` |

### 2.2 Heuristic Pre-Ranking

- Feature assembly: collect from Trend + Catalog + Graph via gRPC
- Weighted scorer with configurable weights in `application.yml`
- Penalty features: hype penalty, abandonment penalty
- Verification: score 10 known technologies; assert sensible ordering

### 2.3 Diversification

- MMR (Maximal Marginal Relevance) with λ=0.7
- Category diversity: ≥ 2 distinct categories in top-5
- Config-tunable parameters

### 2.4 Graph/Adjacency — Real Implementation

- Load dependency edges from `dependencies.parquet`
- Co-occurrence heuristic: technologies in same repos → `commonly_used_with`
- `GetAdjacent` returns 1-hop neighbors with edge type & weight
- Offline graph features via **NetworkX** (not hand-rolled):
  - `networkx.pagerank()` for dependency centrality
  - `networkx.betweenness_centrality()` for bridge technologies
  - `networkx.community.louvain_communities()` for ecosystem clustering

### 2.5 Insight Service — Structured Explanation

- Spring AI setup with OpenAI-compatible backend
- Tool-calling: LLM calls Trend, Graph, Catalog services for evidence
- **Native structured output**: `ChatClient.entity(ExplanationResult.class)` — schema-enforced JSON
- LLM usage metrics via Micrometer (tokens, latency, throttle count)
- **Bucket4j** for rate limiting LLM calls (not hand-rolled token bucket)
- **Resilience4j** `@CircuitBreaker` + `@Retry` on LLM calls
- Fallback: template-based explanation when LLM unavailable/throttled

### 2.6 GraphQL API — Full Discovery

| Query | Implementation |
|-------|---------------|
| `discoverTechnologies(query, context)` | Full pipeline: candidates → rank → explain |
| `compareTechnologies(ids)` | Side-by-side trend + health + adjacency |
| `trendingNow(category, limit)` | Top-N by recent momentum/breakout |

### 2.7 Frontend — Discovery UI

- Discovery page with recommendation results
- Comparison view (side-by-side tech cards)
- "Why this recommendation?" section per result
- Trending sidebar

### M2 Done Criteria

- [ ] `discoverTechnologies("workflow orchestration")` returns top-10 ranked results
- [ ] Candidate generation and ranking are separate code paths
- [ ] At least two candidate providers implemented or stubbed behind provider interfaces
- [ ] Ranker uses active `ranking_policy` and `feature_set` contract
- [ ] Recommendation output includes reason refs and optional debug trace (`debug: true`)
- [ ] Heuristic ranker beats popularity-only baseline on 20 curated test queries
- [ ] At least one session/behavior signal (e.g., recent search) affects recommendation output
- [ ] Structured concurrency in gateway: parallel fan-out measured and logged
- [ ] LLM explanation wired but async/optional; tokens and throttle events visible in Grafana
- [ ] Frontend renders discovery results and explanations

---

## Milestone 3: Streaming, Freshness & Feedback Loop

> **Deliverable:** Source event replay updates hot freshness counters. User behavior events are ingested as first-class events. Session/profile projection updated from behavior events. At least one visible ranking change driven by freshness or user feedback.

### 3.1 Event Replay Producers (Python)

| Producer | Source → Redpanda Topic |
|----------|------------------------|
| GH Archive replayer | Curated JSON slices → `github_events` |
| HN replayer | HN snapshot filtered → `hn_posts` |
| Package replayer | PyPI stats slices → `package_events` |

Configurable: replay speed, time window, event filtering.

### 3.2 Streaming Signal Service — Real Processing

- **Spring Kafka** `@KafkaListener` for consumers — not raw KafkaConsumer boilerplate
- Entity resolution: event → `technology_id` via Catalog gRPC call with **Caffeine** local cache
- Redis counters via **Spring Data Redis** `RedisTemplate` (`INCR` with TTL for 1hr, 6hr, 24hr)
- Delta computation → freshness boost feature
- Streaming deltas available to Recommendation service via Redis

### 3.3 Recommendation Refresh

- Freshness boost integrated into ranking feature set
- Before/after demo script: (1) query recs → (2) replay event burst → (3) query again → (4) show rank changes
- Grafana panel: event ingestion rate, entity resolution hit rate, recommendation drift

### M3 Done Criteria

- [ ] Replay 1000 GH Archive events → visible ranking shift via freshness counters
- [ ] User behavior events ingested as first-class events (search, click, view)
- [ ] Session/profile projection updated from at least one behavior event type
- [ ] Canonical entity and ranking truth remain governed by batch/control-plane stores
- [ ] Redis/session/profile updates can be replayed or reconstructed from event history
- [ ] Consumer lag stays under 60s during replay
- [ ] Dashboard shows ingestion rate and recommendation delta

---

## Milestone 4: Durable Session Profile & Behavioral Personalization

> **Deliverable:** Durable multi-session profile. Behavioral embeddings. Profile inspection/debug. Deeper personalization visible in recommendations.

### 4.1 User Behavior Pipeline (Full)

Analytics events (wired since M0) now power real personalization:

| Step | What |
|------|------|
| Event schema | `{visitor_id, session_id, event_type, entity_id, query, timestamp, metadata}` |
| Event flow | Frontend → analytics sink → Redpanda `user_events` → consumer → Postgres |
| Profile builder | Batch job: aggregate events → `visitor_profile` table |
| Profile features | Interest clusters, ecosystem affinity, intent mode, maturity preference |

### 4.2 Session-Aware Reranking

- Profile features added to ranking: `recent_search_affinity`, `click_affinity`, `return_visit_persistence`
- Intent detection (rule-based): broad search → learn, repeated comparison → compare, same entity → evaluate
- Reranking: session-aware features modify final score; configurable weight

### 4.3 Portfolio-Based Personalization

How the model personalizes per user's portfolio:

1. **Behavioral embedding** — Aggregate entity embeddings from user's clicks/searches into a "user interest vector"
2. **Skill adjacency** — Compare user interest vector against candidate technology embeddings; surface technologies in the user's "learning frontier"
3. **Ecosystem drift detection** — If user's recent behavior shifts from backend Java to AI infra, recommendation weights adjust to favor the new direction
4. **Multi-session learning** — Rolling window profile builds across visits; recent sessions weighted higher

### M4 Done Criteria

- [ ] Durable multi-session profile stored and inspectable
- [ ] Behavioral embedding computed and used in ranking
- [ ] Visitor searches 3 times → 4th search shows personalized results different from anonymous baseline
- [ ] Profile inspection/debug API or UI shows session-derived score contributions
- [ ] Intent detection correctly classifies "learn" vs "compare" on 10 test scenarios
- [ ] Event pipeline end-to-end: click → event → profile update → reranked results

---

## Milestone 5: Learned Ranker & Offline Evaluation

> **Deliverable:** XGBoost/ONNX learned ranker trained on external + self-supervised signals demonstrably beats deterministic heuristic baseline. Offline eval pipeline automated.

### 5.1 Pseudo-Label Generation

| Source | Method |
|--------|--------|
| SO Survey "want to learn" | Direct relevance signal — these are technologies developers self-reported interest in |
| Cross-source agreement | Technologies ranking highly in ≥ 3 sources → strong positive label |
| Implicit user feedback | Clicked/saved in session → positive; shown but not clicked → soft negative |
| Temporal holdout | Predict 6-month growth from current features; validate against actual |
| Graph contrastive | Augmented graph views → consistent embeddings across perturbations |

### 5.2 Training

- Feature snapshot → versioned parquet
- Contrastive pre-training via **PyTorch Geometric** (`torch_geometric`) + `InfoNCE` loss from `pytorch-metric-learning`
- `XGBRanker` with `rank:ndcg` objective on pseudo-labels (not building a ranker from scratch)
- Model artifacts: saved model + feature stats + metadata

### 5.3 Evaluation

Use `scikit-learn` and `ranx` for metrics — don't implement nDCG from scratch:

| Metric | Library | Target |
|--------|---------|--------|
| nDCG@10 | `sklearn.metrics.ndcg_score` | > 0.65 (vs heuristic baseline) |
| Recall@20 | `sklearn.metrics.recall_score` (binarized) | > 0.80 |
| Category diversity | Custom (Polars `group_by`) | > 0.40 |
| Stability (rank correlation) | `scipy.stats.kendalltau` | > 0.85 |

### 5.4 Model Serving

- Convert via `onnxmltools.convert_xgboost()` → `.onnx` file
- Serve via **ONNX Runtime Java** (`com.microsoft.onnxruntime:onnxruntime`) — singleton `OrtSession`, thread-safe
- Feature flag: `ranking.model=heuristic|learned`
- Auto-fallback to heuristic if any metric degrades

### M5 Done Criteria

- [ ] Trained model beats heuristic on nDCG@10 by ≥ 5%
- [ ] No manual labels required — all training data from external sources + behavior
- [ ] Evaluation report generated automatically
- [ ] Model version tracked in metadata table

---

## Milestone 6: Polish & Demo

> **Deliverable:** Portfolio-quality demo with complete story.

### 6.1 Feature Completion

- [ ] Watchlist with delta tracking (persisted via visitor ID + backend)
- [ ] Comparison workflow UI (user-initiated compare basket, max 4 items)
- [ ] "Why this recommendation?" interactive drill-down
- [ ] Scenario exploration ("If I move from Java backend to AI infra...")
- [ ] Rising alternatives panel for established technologies

### 6.2 Observability Polish

- [ ] Complete Grafana dashboard suite
- [ ] GC analysis dashboard (ZGC pause distribution, allocation rate)
- [ ] Load test results documented

### 6.3 Demo & Docs

- [ ] 5-minute demo script with talking points
- [ ] Architecture walkthrough document
- [ ] README with setup instructions: `make dev` → everything running
- [ ] Screen recording of key flows

---

## Component Bootstrap Matrix

Quick reference — what gets built in each milestone:

| Component | M0 | M1 | M2 | M3 | M4 | M5 | M6 |
|-----------|----|----|----|----|----|----|-----|
| **Mono-repo + Starter** | ✅ | — | — | — | — | — | — |
| **Docker Compose** | ✅ infra | +services | — | +producers | — | — | — |
| **Proto/gRPC** | stubs | real | full | +streaming | +events | — | — |
| **Entity Catalog** | stub | ✅ | — | — | — | — | — |
| **Trend Signal** | stub | ✅ batch | — | +streaming | — | — | — |
| **Recommendation** | stub | — | ✅ heuristic | +freshness | +personal | ✅ learned | — |
| **Graph/Adjacency** | stub | — | ✅ | — | — | — | — |
| **Insight/Explanation** | stub | — | ✅ LLM | — | — | — | polish |
| **Streaming Signal** | stub | — | — | ✅ | +user events | — | — |
| **Batch Pipeline** | — | ✅ core | +graph | +replay | +profiles | +training | — |
| **Training Pipeline** | — | — | — | — | — | ✅ | — |
| **Frontend** | ✅ shell | +real data | +discovery | — | +personal | — | ✅ polish |
| **Analytics Events** | ✅ wired | +stored | — | — | ✅ powers ranking | — | — |
| **Observability** | ✅ basic | +dashboards | +rec+LLM | +streaming | +session | +eval | ✅ complete |

---

## Quality Gates (Go / No-Go at Each Milestone)

| Gate | Criteria | If Failing |
|------|----------|------------|
| **M0 → M1** | All services boot; frontend renders; events fire | Fix foundation before adding data |
| **M1 → M2** | Entity resolution precision > 80%; ≥ 500 entities | Iterate entity resolution; don't build ranking on bad data |
| **M2 → M3** | Heuristic beats popularity baseline | Fix ranking features before adding streaming complexity |
| **M3 → M4** | Streaming events cause visible ranking shift | Fix streaming pipeline before building personalization |
| **M4 → M5** | Personalized results differ from anonymous | Fix profile/reranking before training ML model |
| **M5 → M6** | Learned ranker beats heuristic by ≥ 5% nDCG | Iterate features/labels; don't polish what doesn't work |

---

## Kill Criteria

Stop or significantly pivot if:

- Entity resolution precision stays below 60% after two full iterations → pivot to curated-only approach (200 hand-picked technologies)
- Heuristic ranking can't beat popularity-only baseline → revisit feature design or data quality
- LLM explanations are consistently unhelpful → drop explanation service, focus on data-driven dashboards instead
- Infrastructure bottleneck can't be resolved within current hardware → simplify architecture (fewer services, merge Trend + Catalog)
