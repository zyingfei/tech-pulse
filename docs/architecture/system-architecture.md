# TechPulse — Technical Specification

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-18
> **Related:** [PRD](./prd.md) · [MVP Plan](../operations/bootstrap-plan.md)

> **Runtime baseline:** Java 21 is the MVP baseline for local development, CI, and deployment. Java 25 remains an experimental future target.

---

## 1. Overview

This document describes the technical architecture for TechPulse — a multi-stage technology recommendation engine. It covers service decomposition, data flow, storage choices, API contracts, and key trade-offs.

### Research Goal

> TechPulse demonstrates modern recommendation-system architecture at MVP scale: event/lake-first data foundation, multi-stage retrieval and ranking, feedback-driven session/profile learning, and serving projections optimized for product latency.

See [PRD §1](../architecture/prd.md) for the full product framing and source-agnostic platform rationale.

### Published Pattern Mapping

TechPulse design choices map to documented patterns from hyperscale recommendation systems:

| Published Pattern | TechPulse Design Choice |
|---|---|
| **YouTube / Google**: candidate generation + ranking as separate passes | Recommendation service separates candidate providers from the deterministic ranker; gateway orchestrates, service ranks. |
| **Meta / Facebook Feed**: inventory → signals → scoring → ranking passes with debug trace | Data plane models recommendations as a multi-pass pipeline; `RankingDebugInfo` exposes score breakdown per result. |
| **Uber Michelangelo**: data lake + streams + feature platform feeding shared serving stores | Raw artifacts feed curated features and serving projections; control plane governs feature and model versions. |
| **LinkedIn**: Kafka streams mirrored to offline storage; nearline serving | Redpanda/user/source events feed both hot projections (Redis) and replayable history; streaming must not mutate canonical truth. |
| **Netflix**: online / nearline / offline personalization split | Online serving from projections, nearline session/profile updates from streaming, offline feature/profile jobs in batch. |
| **ByteDance**: recent feedback and interaction drift matter for real-time reranking | MVP captures session behavior (search, click, view) and updates session/profile projections; online training is future scope. |

MVP does not require production lakehouse infrastructure. The design is intentionally achievable with JSONL/Parquet/Postgres/pgvector/Redis/Redpanda.

The system emulates hyperscale recommender architecture without requiring production lakehouse infrastructure:

```
raw source records + user behavior events
        ↓
metadata envelope
        ↓
raw artifact / event log  (data/raw/)
        ↓
curated datasets  (data/curated/)
        ↓
feature / embedding / profile derivation
        ↓
serving projections  (Postgres / pgvector / Meilisearch / Redis)
        ↓
candidate generation
        ↓
deterministic ranking
        ↓
explanation / debug trace
        ↓
GraphQL API + UI
        ↓
feedback loop
```

### Data Layering Model

| Layer | Purpose | Schema Strictness | MVP Representation |
|---|---|---|---|
| Raw | Preserve original source records and user behavior events | Loose | `data/raw/<source>/...`, JSONL/Parquet, append-only event log |
| Envelope / Bronze | Add provenance, identity, timestamps, ingestion version, payload format | Medium | metadata fields attached to raw records/events |
| Curated / Silver | Normalize into canonical item/action/profile concepts | Stronger | `data/curated/*.parquet`, canonical entity/profile/feature snapshots |
| Serving / Gold | Build recommendation-ready low-latency views | Strict | Postgres, pgvector, search index, Redis/session/profile projections |

Raw and curated layers are data-truth layers for replay, schema evolution, and offline derivation; user-facing APIs read from serving projections.

### Hyperscale-to-MVP Mapping

| Hyperscale Concept | MVP Substitute |
|---|---|
| S3 / HDFS data lake | local filesystem, object storage path, or MinIO |
| Iceberg / Hudi / Delta | JSONL/Parquet with versioned folders |
| Kafka / Pulsar | Redpanda or simple append-only event log |
| Flink / Samza | simple consumer worker / Spring Kafka consumer |
| Feature store | Postgres tables plus Redis/Caffeine caches |
| Vector retrieval infrastructure | Postgres + pgvector |
| Search infrastructure | Postgres FTS or Meilisearch, depending current repo direction |
| Learned ranker | deterministic weighted/rule ranker first |
| Online training | session profile update first |
| Full ML platform | debug-friendly ranking pipeline and offline evaluation later |

The MVP emulates hyperscale architecture shape without implementing hyperscale infrastructure prematurely.

### Design Principles

1. **Deterministic hot path** — Core ranking runs without LLM calls; results are reproducible
2. **Paved road** — All services share a common starter with security, tracing, metrics, and resiliency
3. **Offline compute, online serve** — Heavy computation happens in batch; serving is fast lookups + lightweight scoring
4. **Full-cycle ownership** — Each service is owned end-to-end: design → build → deploy → operate
5. **Structured output** — LLM responses use native structured output (JSON schema enforcement) for reliability
6. **Use mature libraries** — No custom algorithms where production-proven OSS exists; prefer well-maintained dependencies over hand-rolled code
7. **Raw-first data foundation** — Preserve raw source records and behavior events before deriving canonical or serving projections
8. **Serving projections, not serving from the lake** — Online APIs read from low-latency stores (Postgres/pgvector/Meilisearch/Redis) derived from raw/curated artifacts
9. **Feedback loop from day one** — User behavior events must be captured generically and become ranking/profile features over time

---

## 2. System Architecture

### 2.1 High-Level Component Diagram

```mermaid
graph TB
    subgraph "Edge Layer"
        FE["Frontend Shell<br/>Vite + React + TypeScript"]
    end

    subgraph "API Gateway"
        GW["GraphQL Gateway<br/>DGS Framework<br/>Spring Boot + Virtual Threads"]
    end

    subgraph "Core Services - gRPC"
        CAT["Entity Catalog<br/>Service"]
        TREND["Trend Signal<br/>Service"]
        REC["Recommendation<br/>Service"]
        GRAPH["Graph/Adjacency<br/>Service"]
        INSIGHT["Insight/Explanation<br/>Service - Spring AI"]
        STREAM["Streaming Signal<br/>Service"]
    end

    subgraph "Data Layer"
        PG["PostgreSQL<br/>+ PGVector"]
        REDIS["Redis<br/>Hot Cache"]
        RP["Redpanda<br/>Event Streams"]
    end

    subgraph "Offline Pipeline"
        BATCH["Batch Ingestion<br/>Python + Polars/DuckDB"]
        RAW["Raw Artifacts + Event Log<br/>data/raw/ (JSONL/Parquet)"]
        CURATED["Curated Datasets<br/>data/curated/ (Parquet)"]
        TRAIN["Model Training<br/>XGBoost/LightGBM"]
        EVAL["Evaluation<br/>Worker"]
    end

    FE --> GW
    GW -->|gRPC| CAT
    GW -->|gRPC| TREND
    GW -->|gRPC| REC
    GW -->|gRPC| GRAPH
    GW -->|gRPC| INSIGHT

    CAT --> PG
    TREND --> PG
    TREND --> REDIS
    REC --> PG
    REC --> REDIS
    GRAPH --> PG
    INSIGHT -->|gRPC tool-calls| TREND
    INSIGHT -->|gRPC tool-calls| GRAPH
    INSIGHT -->|gRPC tool-calls| CAT

    STREAM --> RP
    STREAM --> REDIS
    RP --> STREAM

    BATCH --> RAW
    RAW --> CURATED
    CURATED --> PG
    CURATED --> TRAIN
    TRAIN --> PG
    EVAL --> PG
```

### 2.2 Request Flow — Discovery Query

```mermaid
sequenceDiagram
    participant User
    participant Frontend as Vite + React Shell
    participant Gateway as GraphQL Gateway
    participant Catalog as Entity Catalog
    participant Trend as Trend Signal
    participant Rec as Recommendation
    participant Insight as Insight Service

    User->>Frontend: searchTechnologies(query)
    Frontend->>Gateway: searchTechnologies(query)
    
    par Structured Concurrency Fan-out
        Gateway->>Catalog: searchEntities(query)
        Gateway->>Trend: getTrendContext(query)
    end

    Gateway->>Rec: rankCandidates(entities, trends, userContext)
    Rec-->>Gateway: rankedResults[]

    Gateway->>Insight: explainTopN(rankedResults, evidence)
    Insight-->>Gateway: explanations[]

    Gateway-->>User: DiscoveryResponse{results, explanations, trends}
```

---

## 3. Service Specifications

### 3.1 GraphQL Gateway (API Federation Layer)

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot 3.4+ + OpenJDK 21 |
| **Framework** | DGS (GraphQL Federation) |
| **Concurrency** | Virtual threads + structured concurrency for parallel fan-out |
| **GC** | Generational ZGC |
| **Auth** | Anonymous-first; first-party cookie for visitor identity |

**Responsibilities:**
- Unified GraphQL API for all client queries
- Parallel fan-out to internal services via gRPC
- Request context propagation (visitor ID, session, tracing)
- Response assembly and field-level latency tracking

**Key Design Decisions:**
- Virtual threads for fan-out (not reactive) — simpler code, better debuggability
- DGS over raw GraphQL Java — aligns with paved-road narrative
- Gateway does NOT hold business logic — pure orchestration

---

### 3.2 Entity Catalog Service

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot 3.4+ + OpenJDK 21 |
| **Storage** | PostgreSQL + PGVector |
| **Search** | Meilisearch (typo-tolerant, instant search-as-you-type) |
| **API** | gRPC |

**Schema — Core Entity:**

```sql
-- type_key and maturity_key reference taxonomy_term(term_key); no hard-coded product enums.
CREATE TABLE technology (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    canonical_name  TEXT NOT NULL UNIQUE,
    display_name    TEXT NOT NULL,
    description     TEXT,
    category_id     UUID REFERENCES category(id),
    type_key        TEXT REFERENCES taxonomy_term(term_key),
    maturity_key    TEXT REFERENCES taxonomy_term(term_key),
    first_seen      DATE,
    created_at      TIMESTAMPTZ DEFAULT now(),
    updated_at      TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE technology_alias (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    technology_id   UUID REFERENCES technology(id) ON DELETE CASCADE,
    alias           TEXT NOT NULL,
    source          TEXT, -- 'wikidata', 'manual', 'heuristic'
    UNIQUE (technology_id, alias)
);

CREATE TABLE technology_embedding (
    technology_id   UUID PRIMARY KEY REFERENCES technology(id),
    embedding       vector(384), -- sentence-transformers/all-MiniLM-L6-v2
    model_version   TEXT,
    updated_at      TIMESTAMPTZ DEFAULT now()
);
```

**Search:**
- **Meilisearch** (`meilisearch-java` SDK) for instant full-text/typo-tolerant search
- Sync entities from Postgres → Meilisearch index via batch pipeline or event listener
- PGVector for semantic similarity (embedding-based)
- Don't hand-roll full-text search — Meilisearch gives search-as-you-type + typo tolerance out of the box

**Entity Resolution Pipeline (using mature libraries, not hand-rolled):**
1. Seed from GitHub metadata snapshot via `datasets` library (HuggingFace)
2. Enrich aliases from Wikidata via `SPARQLWrapper`
3. Fuzzy matching with **Splink** (Fellegi-Sunter model, DuckDB backend) for scalable dedup
4. **RapidFuzz** for string similarity scoring (Levenshtein, Jaro-Winkler) — replaces hand-rolled normalization
5. Manual curation for top-200 entities via seed CSV
6. Embedding-based merge candidates via `sentence-transformers` cosine similarity

---

### 3.3 Trend Signal Service

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot 3.4+ + OpenJDK 21 |
| **Storage** | PostgreSQL (trend tables) + Redis (hot windows) |
| **API** | gRPC |

**Schema — Trend Metrics:**

```sql
CREATE TABLE trend_metric (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    technology_id   UUID REFERENCES technology(id),
    source          TEXT NOT NULL, -- 'github', 'hn', 'so_survey', 'pypi', 'npm'
    metric_name     TEXT NOT NULL, -- 'star_count', 'discussion_velocity', 'download_count'
    period          TEXT NOT NULL, -- '2025-Q4', 'W15', '01'
    value           DOUBLE PRECISION,
    computed_at     TIMESTAMPTZ DEFAULT now(),
    UNIQUE (technology_id, source, metric_name, period)
);

CREATE TABLE trend_summary (
    technology_id       UUID PRIMARY KEY REFERENCES technology(id),
    growth_1y           DOUBLE PRECISION,
    cagr_3y             DOUBLE PRECISION,
    breakout_score      DOUBLE PRECISION,
    momentum_score      DOUBLE PRECISION,
    discussion_velocity DOUBLE PRECISION,
    freshness_ts        TIMESTAMPTZ,
    computed_at         TIMESTAMPTZ DEFAULT now()
);
```

**Feature Computation (using scipy/sklearn, not hand-rolled math):**

| Feature | Implementation | Window |
|---------|---------------|--------|
| 1y growth rate | Polars arithmetic on time-series | 12 months |
| 3y CAGR proxy | Polars arithmetic | 36 months |
| Breakout score | `scipy.stats.zscore` on recent vs trailing window | 90-day vs 1yr |
| Momentum | `sklearn.linear_model.LinearRegression` on monthly values | 12 months |
| Discussion velocity | Polars `group_by` + rolling window | 3 months |
| Change-point detection | `ruptures` library (PELT algorithm) for trend inflection points | variable |

---

### 3.4 Streaming Signal Service

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot 3.4+ + OpenJDK 21 |
| **Messaging** | Redpanda (Kafka-compatible) |
| **Consumer** | **Spring Kafka** (`spring-kafka`) — not hand-rolled Kafka clients |
| **Storage** | Redis (short-window counters) via **Spring Data Redis** |

**Topics:**

| Topic | Source | Payload |
|-------|--------|---------|
| `github_events` | GH Archive replay | `{type, repo, action, timestamp}` |
| `hn_posts` | HN snapshot replay | `{id, title, url, score, timestamp}` |
| `package_events` | PyPI/npm replay | `{package, version, downloads, timestamp}` |
| `user_events` | Frontend analytics | `{visitor_id, session_id, event_type, entity_id, query, timestamp}` |

**Where does streaming data come from in the MVP?**

The MVP does **not** rely on live external APIs. Instead, all streaming data is **replayed from historical snapshots**:

1. **GH Archive slices** — Download curated time windows (e.g., 30-day slices), replay events into Redpanda at configurable speed (1x, 10x, 100x)
2. **HN snapshot** — Historical posts filtered to tech-relevant items, replayed chronologically
3. **PyPI/npm stats** — Historical download stats replayed as events
4. **User behavior events** — Generated by the frontend analytics layer (search, click, view, save events from real UI interactions)

This gives a fully deterministic streaming pipeline that can demo real-time ranking drift without depending on external APIs.

**Replay Design:**
- Python producer scripts use `confluent-kafka` Python client to publish parquet slices to Redpanda
- Java consumers use `@KafkaListener` (Spring Kafka) — no raw KafkaConsumer boilerplate
- Entity resolution via gRPC call to Catalog with **Caffeine** local cache (not hand-rolled cache)
- Redis counters via Spring Data Redis `RedisTemplate` — `INCR` with TTL
- Delta computation: `current_window - previous_window` for freshness boost

---

### 3.5 Recommendation Service

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot 3.4+ + OpenJDK 21 |
| **Storage** | PostgreSQL + Redis |
| **API** | gRPC |

**Multi-Stage Pipeline** (simplified — see [data-plane.md](../architecture/data-plane.md#52-online-ranking-stages) for detailed stage breakdown):

```mermaid
graph LR
    A["Stage 1<br/>Candidate Generation<br/>100-1000 items"] --> B["Stage 2<br/>Pre-Ranking<br/>~100 items"]
    B --> C["Stage 3<br/>Fine Ranking<br/>Top-N"]
    C --> D["Stage 4<br/>Diversification<br/>+ Explanation"]
```

**Stage 1 — Candidate Generation:**
- Popularity priors (star count, download count)
- Category co-occurrence (same category as query entity)
- Embedding similarity (PGVector nearest neighbors, k=50)
- Graph neighborhood (1-hop adjacent technologies)
- Recent growth filter (breakout_score > threshold)

**Stage 2 — Pre-Ranking (Heuristic Features):**

| Feature | Weight (initial) | Source |
|---------|------------------|--------|
| trend_slope | 0.20 | Trend Service |
| momentum_12m | 0.15 | Trend Service |
| ecosystem_health | 0.15 | Catalog + Graph |
| user_skill_overlap | 0.15 | User Context |
| breakout_score | 0.10 | Trend Service |
| maturity_stability | 0.10 | Catalog |
| package_centrality | 0.08 | Graph Service |
| hype_penalty | -0.07 | Computed |

**Stage 3 — Fine Ranking (MVP: deterministic only):**
- MVP: Weighted heuristic ensemble (configurable weights in `application.yml`)
- Active `feature_set` and `ranking_policy` govern which features and weights are used
- Optional LLM-backed explanation is called *after* ranking, never inside it
- Later milestone: `XGBRanker` with `rank:ndcg` objective, served via **ONNX Runtime Java** (`com.microsoft.onnxruntime:onnxruntime`)

**Stage 4 — Diversification:**
- MMR (Maximal Marginal Relevance) — use implementation from **LangChain's** `maximal_marginal_relevance` or port the ~20-line standard algorithm
- Minimum 2 categories in top-5 results

**Personalization per user's portfolio:**
- Visitor profile features (interest clusters, ecosystem affinity) injected at Stage 2 as additional scoring features
- `user_skill_overlap` computes semantic similarity between user's browsing history embedding and candidate technology embedding
- Intent mode (learn/compare/evaluate/monitor) shifts feature weights — e.g., "compare" mode boosts tradeoff diversity, "learn" mode boosts skill adjacency
- Session-level features (recent searches, click recency) provide short-term personalization
- Multi-session profile provides long-term interest drift detection

---

### 3.6 Graph / Adjacency Service

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot + OpenJDK 21 |
| **Storage** | PostgreSQL (relational graph edges) |
| **API** | gRPC |

**Edge Tables:**

```sql
CREATE TABLE tech_adjacency (
    source_id       UUID REFERENCES technology(id),
    target_id       UUID REFERENCES technology(id),
    relation_type   TEXT NOT NULL, -- 'commonly_used_with', 'alternative_to', 'depends_on'
    weight          DOUBLE PRECISION DEFAULT 1.0,
    source_data     TEXT, -- 'deps_dev', 'github_co_occurrence', 'manual'
    PRIMARY KEY (source_id, target_id, relation_type)
);

CREATE TABLE tech_category (
    technology_id   UUID REFERENCES technology(id),
    category_id     UUID REFERENCES category(id),
    PRIMARY KEY (technology_id, category_id)
);
```

**Graph Features Computed Offline (using NetworkX, not hand-rolled):**
- Dependency centrality: `networkx.pagerank()` on `depends_on` edges
- Betweenness centrality: `networkx.betweenness_centrality()` for bridge technologies
- Ecosystem breadth: `networkx.ego_graph()` → count distinct categories in 1-hop neighbors
- Co-occurrence strength: `networkx.common_neighbors()` weighted by repo count
- Community detection: `networkx.community.louvain_communities()` for ecosystem clustering

NetworkX is sufficient for <10k technology nodes. If graph grows larger, swap to **igraph** (C-backed, 100x faster) with same API patterns.

---

### 3.7 Insight / Explanation Service

| Attribute | Value |
|-----------|-------|
| **Runtime** | Spring Boot 3.4+ + OpenJDK 21 + Spring AI |
| **LLM** | OpenAI-compatible API (pluggable backend — Ollama, vLLM, OpenAI, etc.) |
| **Pattern** | LLM as controller — tool-calls gRPC services for evidence |

**Design — NOT in the hot ranking path:**
- Called *after* ranking is complete
- Uses tool-calling pattern: LLM calls Trend, Graph, and Catalog services to gather evidence
- **Structured output enforced** via Spring AI's native JSON schema support

**Spring AI Best Practices Applied:**

1. **Native Structured Output** — Use `ChatClient.entity(ExplanationResult.class)` with JSON schema enforcement, not prompt-based formatting
2. **Java Records with Annotations** — All response types are `record` classes with `@JsonPropertyDescription` for field semantics
3. **Tool Calling Separation** — Tool definitions (gRPC calls to Trend, Graph, Catalog) are separate from structured output; tools gather evidence, structured output formats the final response
4. **Observability** — `SimpleLoggerAdvisor` for debugging LLM request/response; Micrometer counters for token usage, latency, error rate
5. **Throttling** — **Bucket4j** (`bucket4j-spring-boot-starter`) for token-bucket rate limiting — not hand-rolled; configurable budget ceiling per hour/day
6. **Resiliency** — **Resilience4j** (`resilience4j-spring-boot3`) for circuit breaker + retry on LLM calls
7. **Fallback** — If LLM unavailable or budget exceeded, return template-based explanation from features

**Structured Output Records:**

```java
public record ExplanationResult(
    @JsonPropertyDescription("One-paragraph explanation of why this technology was recommended")
    String summary,
    
    @JsonPropertyDescription("Source-backed evidence items supporting the recommendation")
    List<EvidenceItem> evidence,
    
    @JsonPropertyDescription("Confidence score between 0.0 and 1.0")
    @JsonProperty(required = true)
    double confidence
) {}

public record EvidenceItem(
    @JsonPropertyDescription("Data source: github, hn, so_survey, pypi, ecosystem")
    String source,
    
    @JsonPropertyDescription("Factual claim supported by data")
    String fact,
    
    @JsonPropertyDescription("Numeric value backing the claim, if applicable")
    Double value
) {}
```

**LLM Usage Metrics (Micrometer):**

| Metric | Type | Tags |
|--------|------|------|
| `techpulse.llm.requests` | Counter | `model`, `status` |
| `techpulse.llm.tokens.input` | Counter | `model` |
| `techpulse.llm.tokens.output` | Counter | `model` |
| `techpulse.llm.latency` | Timer | `model` |
| `techpulse.llm.errors` | Counter | `model`, `error_type` |
| `techpulse.llm.throttled` | Counter | `model` |

---

### 3.8 Model Training — Self-Supervised Approach

**No manual labeling required.** Instead of 1,000 expert-judged labels, use external data and self-supervised signals:

#### External Label Sources

| Source | Signal | Label Type |
|--------|--------|-----------|
| Stack Overflow Survey "want to learn" | Technologies developers intend to adopt | Positive relevance for "learn" intent |
| GitHub star velocity | Technologies gaining traction | Positive relevance for "rising" |
| HN front-page frequency | Technologies getting attention from early adopters | Breakout validation |
| Package download growth | Technologies with real adoption growth | Adoption confirmation |
| Deps.dev dependency count growth | Technologies becoming ecosystem infrastructure | Durability signal |

#### Self-Supervised Contrastive Learning (using existing frameworks)

1. **Implicit feedback from user behavior** — Clicks, dwell time, saves, and return visits create positive pairs; unclicked results in the same session create negatives
2. **Graph contrastive learning** — Use **PyTorch Geometric** (`torch_geometric`) for graph augmentation (edge dropout, feature masking) and contrastive loss (`InfoNCE` from `pytorch-metric-learning`) — not hand-rolled
3. **Cross-source agreement** — Technologies that rank highly across multiple independent sources (GH + HN + SO + PyPI) form strong positive labels; single-source spikes are potential noise/hype
4. **Temporal holdout validation** — Use data up to time T to predict which technologies will grow at T+6mo; validate against actual growth

#### Training Pipeline

```mermaid
graph LR
    A["Feature Snapshot<br/>(versioned parquet)"] --> B["Pseudo-Label<br/>Generation"]
    B --> C["Contrastive<br/>Pre-training"]
    C --> D["XGBoost/LightGBM<br/>Fine Ranking"]
    D --> E["Offline Eval<br/>(nDCG, diversity)"]
    E -->|beats baseline| F["Publish Model"]
    E -->|doesn't beat| G["Iterate Features"]
```

---

## 4. Data Pipeline Architecture

### 4.1 Batch Pipeline

The pipeline follows a raw-first layered layout. Source records are preserved before canonical entity projection, and serving projections are derived separately from curated artifacts.

```mermaid
graph LR
    subgraph "Sources (example — not fixed product identity)"
        GH["GitHub Metadata<br/>Snapshot"]
        HN["HN Snapshot"]
        SO["SO Survey CSVs"]
        PKG["PyPI/npm<br/>Metadata"]
        WD["Wikidata<br/>Tech Subset"]
    end

    subgraph "Ingest — raw artifact with metadata envelope"
        INGEST["Source ingestion<br/>data/raw/<source>/..."]
    end

    subgraph "Curate — canonical projection"
        NORM["Entity normalization<br/>data/curated/entity_snapshot.parquet"]
        FEAT["Feature computation<br/>data/curated/recommendation_features.parquet"]
        EMB["Embedding generation<br/>data/curated/embeddings"]
    end

    subgraph "Serve — load/index publish"
        PG2["PostgreSQL<br/>(canonical + trend tables)"]
        VEC["PGVector<br/>(embeddings)"]
        SEARCH["Meilisearch<br/>(search index)"]
    end

    GH --> INGEST
    HN --> INGEST
    SO --> INGEST
    PKG --> INGEST
    WD --> INGEST

    INGEST --> NORM
    NORM --> FEAT
    NORM --> EMB
    FEAT --> PG2
    EMB --> VEC
    NORM --> SEARCH
```

**MVP artifact layout:**

```
data/raw/<source>/...                              # preserved source records
data/curated/entity_snapshot.parquet               # canonical entity projection
data/curated/entity_aliases.parquet
data/curated/trend_metric.parquet
data/curated/tech_adjacency.parquet
data/curated/recommendation_features.parquet
data/serving/                                      # or Postgres-loaded serving projections
```

**Metadata envelope fields (preserved on every raw artifact):**

```
source_id, source_type, external_id, raw_uri, fetched_at,
source_updated_at, content_hash, ingestion_version, payload_format
```

**Pipeline Runtime:**
- **Polars** for transforms (not pandas — faster, lazy evaluation)
- **DuckDB** for ad-hoc analysis and SQL on parquet
- **Prefect** for pipeline orchestration — not cron or hand-rolled scheduling. Gives retry, logging, observability, and DAG visualization with minimal overhead
- **datasets** (HuggingFace) for downloading snapshots
- **SPARQLWrapper** for Wikidata queries

**Versioning:** All parquet outputs tagged with `dataset_date` and `pipeline_version`. Pipeline summary prints per-source row counts, artifact paths, and output sizes.

---

## 5. API Contract — GraphQL Schema (Key Types)

> **Moved:** The GraphQL schema definition has been relocated to [`docs/api/public-graphql.md`](../api/public-graphql.md). Refer to that file for the full data-plane GraphQL specification including types, queries, and responses.

---

## 6. Internal Communication — gRPC Contracts

> **Moved:** The gRPC service definitions have been relocated to [`docs/api/internal-grpc.md`](../api/internal-grpc.md). Refer to that file for the complete control-plane service contracts (EntityCatalog, Trend, Recommendation, Graph, Insight, Streaming).

---

## 7. Paved-Road Starter

Every service includes the shared Spring Boot starter:

| Concern | Implementation |
|---------|---------------|
| **Security** | mTLS for gRPC; API key for external GraphQL |
| **Tracing** | OpenTelemetry auto-instrumentation (`opentelemetry-javaagent`) → Jaeger/Tempo |
| **Metrics** | Micrometer → Prometheus → Grafana |
| **LLM Metrics** | Token usage, latency, throttle counts via Micrometer |
| **Rate Limiting** | **Bucket4j** (`bucket4j-spring-boot-starter`) — token-bucket, Redis-backed for distributed |
| **Resiliency** | **Resilience4j** (`resilience4j-spring-boot3`) — circuit breakers, retries, bulkheads |
| **Caching** | **Caffeine** (`spring-boot-starter-cache` + Caffeine) for local caches; Spring Data Redis for distributed |
| **Health** | Spring Actuator + readiness/liveness probes |
| **Logging** | Structured JSON logs with trace correlation (`logback-json-classic`) |
| **Config** | Spring Cloud Config or env-based |

---

## 8. Observability Dashboards

| Dashboard | Key Panels |
|-----------|-----------|
| **Gateway** | GraphQL field latency (p50/p95/p99), fan-out parallelism, error rate |
| **Recommendation** | Candidate gen latency, ranking latency, cache hit ratio, result diversity |
| **Trend** | Feature freshness, signal lag, source health |
| **Streaming** | Event ingestion rate, consumer lag, entity resolution miss rate |
| **Infrastructure** | GC pause distribution, heap allocation rate, thread pool saturation |
| **LLM Usage** | Token consumption, cost estimate, throttle rate, error rate, latency |
| **Personalization** | Session event rate, profile freshness, reranking impact |

---

## 9. Key Trade-offs & Decisions

| Decision | Chosen | Alternative Considered | Rationale |
|----------|--------|----------------------|-----------|
| GraphQL over REST | GraphQL (DGS) | REST + OpenAPI | Richer client queries; aligns with paved-road narrative |
| gRPC over HTTP/JSON internally | gRPC + Protobuf | REST + JSON | Stricter contracts; lower overhead |
| PGVector over dedicated vector DB | PGVector | Qdrant, Milvus | Fewer moving parts for MVP; sufficient at <10k entities |
| Virtual threads over reactive | Virtual threads | Project Reactor | Simpler code; better debugging; modern JVM showcase |
| Heuristic ranking first | Weighted ensemble | Jump to ML | Interpretable baseline required before learned ranker has value |
| LLM as controller, not scorer | Tool-calling pattern | LLM in ranking loop | Deterministic hot path; latency control; cost control |
| OpenAI-compatible API | Pluggable backend | Hard-coded provider | Hook up any backend later; throttle + metrics from day one |
| Structured output over prompt parsing | Native JSON schema | Regex/prompt-based | Guaranteed schema conformance; Spring AI best practice |
| Self-supervised labels | Contrastive + external signals | Manual expert labels | Scalable; no annotation bottleneck; leverages existing data |
| Relational graph edges over graph DB | Postgres tables | Neo4j, JanusGraph | Sufficient for 1-2 hop queries; fewer ops dependencies |
| Redpanda over Kafka | Redpanda | Apache Kafka | Lighter resource footprint; Kafka-compatible API |
| Meilisearch over raw SQL search | Meilisearch | Postgres FTS / Elasticsearch | Instant typo-tolerant search with zero config; far lighter than ES |
| Splink over hand-rolled dedup | Splink + RapidFuzz | Custom normalization scripts | Battle-tested probabilistic matching; saves weeks of iteration |
| NetworkX over custom graph code | NetworkX | Hand-built PageRank | Standard graph algorithms library; swap to igraph if perf matters |
| ONNX Runtime over custom inference | ONNX Runtime Java | Custom model loading | Industry standard; thread-safe; GPU-ready if needed |
| Bucket4j over custom rate limiter | Bucket4j | Custom token bucket | Production-proven; Redis-backed distributed support |

---

## 10. Infrastructure

Start lean. Measure actual load. Scale only what's slow.

### Docker Compose (Local Dev)

| Component | Image |
|-----------|-------|
| PostgreSQL 16 + PGVector | `pgvector/pgvector:pg16` |
| Redis 7 | `redis:7-alpine` |
| Redpanda | `redpandadata/redpanda` |
| Meilisearch | `getmeili/meilisearch` |
| Prometheus | `prom/prometheus` |
| Grafana | `grafana/grafana` |

All JVM services run via Docker Compose in dev. No fixed resource allocations — let the OS manage, then profile and tune as needed.

### K3s (Home-lab)

Kubernetes manifests available for when local compose isn't enough. Don't optimize for this until the services are functionally complete.

---

## 11. Security Considerations

| Concern | Approach |
|---------|----------|
| No user PII in MVP | Anonymous visitor ID only; no email, no auth |
| Service-to-service auth | mTLS with shared CA (home-lab) |
| External API | Rate limiting at Cloudflare edge; optional API key |
| Data provenance | All data from public sources; license compliance tracked per source |
| LLM prompt safety | Input sanitization before LLM calls; output validated against schema |

---

## Appendix: Dependency Reference

Every library mentioned in this spec. No custom algorithms where these exist.

### Java (Gradle / Maven)

| Dependency | Artifact | Purpose |
|-----------|----------|---------|
| Spring Boot 3.x | `org.springframework.boot:spring-boot-starter-*` | Application framework |
| DGS Framework | `com.netflix.graphql.dgs:graphql-dgs-spring-graphql-starter` | GraphQL federation |
| Spring AI | `org.springframework.ai:spring-ai-openai-spring-boot-starter` | LLM integration (OpenAI-compatible) |
| Spring Kafka | `org.springframework.kafka:spring-kafka` | Kafka/Redpanda consumers |
| Spring Data Redis | `org.springframework.boot:spring-boot-starter-data-redis` | Redis access |
| gRPC Spring Boot | `net.devh:grpc-spring-boot-starter` | gRPC server/client |
| Protobuf | `com.google.protobuf:protobuf-java` | Contract definitions |
| PGVector Java | `com.pgvector:pgvector` | Vector operations in JDBC |
| Meilisearch Java | `com.meilisearch.sdk:meilisearch-java` | Full-text search client |
| Bucket4j | `com.bucket4j:bucket4j-spring-boot-starter` | Rate limiting (token bucket) |
| Resilience4j | `io.github.resilience4j:resilience4j-spring-boot3` | Circuit breakers, retries, bulkheads |
| Caffeine | `com.github.ben-manes.caffeine:caffeine` | Local in-memory cache |
| ONNX Runtime | `com.microsoft.onnxruntime:onnxruntime` | ML model inference (XGBoost via ONNX) |
| Flyway | `org.flywaydb:flyway-core` | Database migrations |
| Micrometer | `io.micrometer:micrometer-registry-prometheus` | Metrics export |
| OpenTelemetry | `io.opentelemetry.javaagent` | Distributed tracing |
| Logback JSON | `ch.qos.logback.contrib:logback-json-classic` | Structured logging |

### Python (pip / uv)

| Dependency | Package | Purpose |
|-----------|---------|---------|
| Polars | `polars` | Data transforms (replaces pandas) |
| DuckDB | `duckdb` | Ad-hoc SQL on parquet |
| Prefect | `prefect` | Pipeline orchestration |
| Splink | `splink` | Entity resolution (Fellegi-Sunter) |
| RapidFuzz | `rapidfuzz` | String similarity (Levenshtein, Jaro-Winkler) |
| sentence-transformers | `sentence-transformers` | Embedding generation |
| HuggingFace Datasets | `datasets` | Dataset downloading |
| SPARQLWrapper | `sparqlwrapper` | Wikidata queries |
| scikit-learn | `scikit-learn` | Linear regression, nDCG, recall |
| scipy | `scipy` | Z-scores, Kendall tau |
| ruptures | `ruptures` | Change-point detection (PELT) |
| NetworkX | `networkx` | PageRank, centrality, community detection |
| XGBoost | `xgboost` | Learning-to-rank (`XGBRanker`) |
| onnxmltools | `onnxmltools` | XGBoost → ONNX conversion |
| PyTorch Geometric | `torch-geometric` | Graph contrastive learning |
| pytorch-metric-learning | `pytorch-metric-learning` | InfoNCE loss |
| ranx | `ranx` | Ranking evaluation metrics |
| confluent-kafka | `confluent-kafka` | Kafka/Redpanda producer |
| psycopg | `psycopg[binary]` | PostgreSQL driver |
| httpx | `httpx` | HTTP client (async-capable) |

### Infrastructure (Docker)

| Component | Image | Purpose |
|-----------|-------|---------|
| PostgreSQL + PGVector | `pgvector/pgvector:pg16` | Primary database + vector search |
| Redis | `redis:7-alpine` | Hot cache + counters |
| Redpanda | `redpandadata/redpanda` | Event streaming (Kafka-compatible) |
| Meilisearch | `getmeili/meilisearch` | Full-text search engine |
| Prometheus | `prom/prometheus` | Metrics collection |
| Grafana | `grafana/grafana` | Dashboards |
