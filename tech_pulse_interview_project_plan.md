# TechPulse: Technology Trend & Recommendation Engine

> ⚠️ **Internal planning doc — not for external distribution.**

## One-line product idea

A modern discovery and recommendation platform that helps engineers, platform teams, and technical leaders decide **what technologies to learn, adopt, compare, or watch** based on ten years of public ecosystem signals plus explicit user intent.

## Architecture fit

It preserves the same architectural shape and talking points as the original interview stack:

- **GraphQL federation** for a unified discovery API
- **gRPC** for internal service contracts and low-latency fan-out
- **Spring Boot** with a paved-road starter for common concerns
- **Virtual threads + structured concurrency** for parallel data fetching
- **Generational ZGC** for stable tail latency under ingestion and ranking load
- **Spring AI** for explainability and analyst-style insight generation
- **Postgres + PGVector + Redis** for durable storage, semantic retrieval, and hot caches

Instead of recommending movies, the system recommends:

- technologies to learn next
- technologies to evaluate for a project
- adjacent tools in an ecosystem
- rising alternatives to an incumbent stack
- content collections such as repos, papers, discussions, and package ecosystems

---

## Product framing

### Example user questions

- "I’m a Java backend engineer moving toward AI infra. What should I learn next?"
- "For platform engineering in 2026, should I invest in Rust, Go, or Java?"
- "What are the fastest-rising OSS technologies around vector DB, workflow orchestration, and MCP tools?"
- "What tools are adjacent to Kubernetes for platform teams, and which are hype versus durable?"
- "Given OCI + Cloudflare + K3s, what stack should I prioritize over the next 12 months?"

### Target users

- senior engineers
- architects
- staff/principal ICs
- CTO/founder types doing stack selection
- developer advocates / analysts

### Core value

The product does not just say what is popular. It explains:

- long-term trend
- recent acceleration or deceleration
- ecosystem health
- adjacency to the user’s current skills
- maturity and adoption risk
- why a recommendation was made

---

## User stories and use cases

### 1. Learn-what-next discovery

**User story:** As a senior backend engineer exploring a new domain, I want the system to recommend technologies to learn next based on my recent searches and current stack, so that I can make a focused learning plan.

**Example use case:** A user repeatedly searches for `vector database`, `RAG orchestration`, and `MCP tools`. The system detects a shift toward AI infrastructure and recommends a ranked shortlist such as Qdrant, Milvus, Temporal, and LangGraph, with explanations tied to long-term trend, ecosystem maturity, and adjacency to the user’s existing Java/Kubernetes background.

### 2. Compare alternatives for a real decision

**User story:** As an architect evaluating multiple technologies, I want side-by-side comparisons that reflect both ecosystem trends and my current intent, so that I can narrow choices faster.

**Example use case:** A user searches `Temporal vs Airflow` and clicks both comparison pages. The system infers evaluation intent and surfaces a comparison view covering trend momentum, contributor health, dependency ecosystem, common use cases, and recommendation confidence.

### 3. Track rising technologies without chasing hype

**User story:** As a staff engineer, I want to discover rising tools that are gaining traction but are not purely hype-driven, so that I can watch the right projects early.

**Example use case:** The system combines Hacker News breakout signals, GitHub activity acceleration, and package ecosystem growth to highlight a small set of rising projects. It then down-ranks projects with weak contributor diversity or unstable release patterns.

### 4. Personalize recommendations from behavioral signals

**User story:** As a returning anonymous visitor, I want recommendations to improve based on my searches, clicks, and saved items, so that I do not need to re-enter my interests every visit.

**Example use case:** A user comes back three times over a week, repeatedly exploring platform engineering, Kubernetes tooling, and Rust. The first-party cookie and session model build a rolling visitor profile, and the homepage shifts from generic recommendations to a more tailored systems-and-platform shortlist.

### 5. Re-rank results when fresh signals arrive

**User story:** As a user monitoring a fast-moving technology area, I want recommendations to react when new public signals arrive, so that the results feel current rather than stale.

**Example use case:** A replayed GH Archive and Hacker News event burst simulates sudden ecosystem activity around a tool. The streaming signal service updates freshness and breakout features, and the recommendation service reranks the affected entities within the next refresh cycle.

### 6. Explain why something was recommended

**User story:** As a technical decision-maker, I want every recommendation to include a clear explanation, so that I can trust and justify the result.

**Example use case:** A user asks why Rust is ranked above Go for platform engineering exploration. The insight service explains that recent behavioral signals show interest in systems programming, while global trend features show strong sustained growth, healthy package activity, and strong adjacency to infrastructure-oriented tooling.

### 7. Build a lightweight watchlist

**User story:** As a user evaluating several technologies over time, I want to save items and revisit them later, so that I can track changes without repeating the same searches.

**Example use case:** A user saves Temporal, OpenTelemetry, and Qdrant. On the next visit, the system shows how their trend scores, discussion velocity, and ecosystem signals changed since the last session.

### 8. Support different intent modes in the same product

**User story:** As a user, I want the system to understand whether I am learning, comparing, evaluating, or monitoring, so that the interface and ranking logic match what I am trying to do.

**Example use case:** A user who searches broad topics like `best workflow orchestration tools` gets exploratory recommendations, while a user who repeatedly searches `Airflow vs Temporal vs Dagster` gets a comparison-first experience with more direct tradeoff summaries.

### 9. Help a founder or CTO shortlist stack bets

**User story:** As a founder or CTO, I want recommendations that balance momentum, maturity, and implementation risk, so that I can shortlist technologies that are both modern and practical.

**Example use case:** A user exploring `edge auth`, `serverless workflows`, and `vector search` gets a shortlist that favors durable tools with healthy ecosystems over projects that are trendy but operationally immature.

### 10. Demonstrate measurable ranking improvement

**User story:** As the builder of the system, I want to compare heuristic ranking and learned ranking on saved benchmark sessions, so that I can prove the recommender is improving.

**Example use case:** The evaluation pipeline replays curated user sessions and compares baseline versus model-based ranking using nDCG, diversity, and stability. The system publishes a new model only when it beats the prior version without becoming overly volatile.

---

## Public data strategy

### Recommended deterministic data sources for v1

For the MVP, prioritize datasets that are deterministic, repeatable, and small enough to curate into a local working set.

#### Core sources

1. **GitHub repo metadata snapshot via Hugging Face**
   - best seed dataset for repo-level popularity, language, forks, stars, issues, creation date, and descriptions
   - much easier than ingesting raw GH Archive first
   - ideal for the initial entity catalog and popularity priors
2. **GH Archive sampled slices**
   - use limited time windows rather than full-history raw ingestion
   - powers event-style trends such as stars, PRs, issues, and release activity
   - good for simulating live streams from historical public events
3. **Stack Overflow Developer Survey CSVs**
   - annual technology adoption and intent-to-learn signal
   - low cost, highly structured, easy to explain
4. **Hacker News snapshot via Hugging Face or public archive**
   - early-adopter attention and discussion velocity
   - useful for breakout and recency signals
5. **Deps.dev or curated package metadata extracts**
   - dependency and ecosystem graph features
   - use a focused subset for npm, PyPI, Maven, or crates rather than full multi-ecosystem ingestion
6. **PyPI / package download statistics subset**
   - concrete package momentum signal
   - easiest to use when narrowed to a curated candidate list
7. **Wikipedia / Wikidata subset**
   - alias resolution, canonical naming, taxonomy support
   - keep only technology-relevant items for v1

A practical MVP should not try to mirror internet-scale ingestion. Instead, build a curated deterministic corpus:

- **GitHub metadata snapshot:** \~2 to 5 GB working set after filtering to relevant languages/categories
- **Hacker News snapshot:** \~8 to 12 GB raw, but smaller after keeping only technology-relevant fields
- **Stack Overflow survey CSVs:** under 1 GB across years
- **GH Archive slices:** 5 to 20 GB depending on chosen windows and event filtering
- **Deps.dev / package subset:** 5 to 20 GB after restricting ecosystems and fields
- **Wikipedia / Wikidata tech subset:** 1 to 5 GB after filtering

This keeps the full local project footprint realistic while still giving enough historical depth for ranking and trend analysis.

### Recommended MVP dataset subset

Start with this deterministic subset:

1. GitHub repo metadata snapshot for entity seeding and baseline popularity
2. Stack Overflow survey CSVs from the last 5 to 8 years for long-term adoption trends
3. Hacker News snapshot for discussion and breakout signals
4. Curated GH Archive slices for selected periods to simulate event streams
5. One package ecosystem subset, preferably **PyPI** or **npm**, plus dependency edges from **Deps.dev** for the same ecosystem
6. Small Wikidata alias/taxonomy subset for canonical entity resolution

### Optional later data sources

- full Stack Overflow posts dump
- job-posting datasets
- Reddit / YouTube / blog corpora
- arXiv / papers metadata for research-driven technologies
- docs and changelog ingestion for explanation grounding

### Canonical entities

The whole product depends on strong entity resolution:

- technology
- framework
- language
- package
- company/vendor
- domain category
- skill/concept

Examples:

- `k8s`, `kubernetes`, `kube` -> one canonical entity
- `postgres`, `postgresql` -> one canonical entity
- `temporal` \(workflow engine\) separated from generic temporal term

### Batch + streaming data strategy

The MVP should reflect a modern 2026 recommendation system with both offline and near-real-time signals.

#### Batch layer

Use scheduled batch jobs for:

- dataset downloads and refreshes
- entity normalization
- feature generation
- embedding generation
- weekly retraining datasets
- offline evaluation snapshots

Recommended implementation:

- Python ETL jobs for dataset loading and normalization
- DuckDB or Polars for local batch transforms
- object-style local storage layout with versioned parquet files
- cron or a lightweight orchestrator for scheduling

#### Streaming layer

Use a lightweight streaming stack for incremental updates:

- **Redpanda** or single-node Kafka for local event streams
- replay historical GH Archive and HN events as simulated live traffic
- compute short-window trend deltas, breakout signals, and freshness boosts

This gives you modern architecture without making the MVP operationally heavy.

### Simulated live stream design

To test recommendation drift and freshness:

- take historical GH Archive event slices and HN events
- replay them into topics such as `github_events`, `hn_posts`, and `package_download_events`
- control playback speed to simulate daily, hourly, or bursty traffic
- compare recommendation output before and after the replay window

This makes the demo much stronger because you can show the ranking react to “incoming” public signals while staying fully deterministic.

### Storage layout for MVP

Use a layered storage model:

- **Postgres** for canonical entities, normalized facts, recommendation results, and evaluation tables
- **PGVector** for entity, content, and user-intent embeddings
- **Redis** for hot windows, top-N caches, and short-lived recommendation materializations
- **Parquet on local disk** for raw snapshots, curated slices, and offline feature generation

### Lightweight feature store approach

Do not introduce a heavyweight feature platform in v1.

Use:

- offline feature tables in Postgres or parquet
- online serving features in Redis and Postgres materialized tables
- a small internal feature library that computes and names features consistently for training and serving

That gives you feature-store discipline without the operational burden.

### Modern but manageable open-source stack choices

For a home-lab-friendly MVP:

- **Spring Boot + Java 25** for serving services
- **Netflix DGS** for GraphQL federation
- **gRPC + Protobuf** for internal calls
- **Postgres + PGVector** for core storage
- **Redis** for hot caches
- **Redpanda** for local streaming
- **Python + Polars or DuckDB** for ETL and model training pipelines
- **XGBoost or LightGBM** for ranking experiments
- **sentence-transformers** for embeddings
- **Micrometer + Prometheus + Grafana** for observability

This stays modern, OSS-first, and runnable on a single VM or small home-lab cluster.

## Recommendation approach

### Recommended baseline architecture

A **multi-stage recommender**, not a single model.

#### Stage 1: Candidate generation

Generate 100–1000 candidate technologies using a mix of:

- popularity priors
- recent growth signals
- skill adjacency
- ecosystem co-occurrence
- semantic similarity from text embeddings
- graph-neighborhood expansion from entity relationships

#### Stage 2: Lightweight pre-ranking

Cheap scoring using hand-built features:

- trend slope
- 12-month acceleration
- GitHub activity health
- package ecosystem centrality
- user-skill overlap
- domain relevance
- maturity / volatility penalties

#### Stage 3: Fine ranking

Use a learned ranker or strong heuristic ensemble to score the final top N. Objective can combine:

- relevance to stated intent
- novelty
- feasibility to learn/adopt
- ecosystem durability
- career leverage

#### Stage 4: Explainability / insight layer

Use **Spring AI** as a controller, not the core scorer. It should:

- call trend services via gRPC tool-calling pattern
- compare evidence from multiple sources
- generate natural-language justification using **native structured output** (JSON schema enforcement, not prompt-based formatting)
- answer questions like "why did Rust outrank Go for this use case?"
- use Java records with `@JsonPropertyDescription` for all response types
- enforce schema via `ChatClient.entity()` for guaranteed parseable output

### Why this is the right choice

- still matches industrial recommendation design
- easy to explain in interviews
- deterministic hot path remains possible
- LLM/agent is added for explanation and workflow orchestration, not core retrieval latency
- structured output guarantees machine-readable responses without fragile prompt engineering

---

## Should this be knowledge-graph based?

### Best answer

**Use a knowledge graph as an augmentation layer, not as the first-system-of-record.**

### What the graph is good for

- canonicalizing entities and aliases
- modeling relationships such as:
  - `technology -> belongs_to -> category`
  - `package -> depends_on -> package`
  - `engineer_skill -> adjacent_to -> technology`
  - `framework -> commonly_used_with -> database`
- expanding related candidates
- creating explainable paths for recommendations

### What not to do first

Do not make a graph database the center of v1 if the main interview goal is to show strong Java microservices + ranking + performance depth.

### Practical v1 choice

Start with:

- relational entities in **Postgres**
- embeddings in **PGVector**
- graph edges as relational tables
- precomputed graph features offline

Move to a dedicated graph system only if:

- multi-hop graph exploration becomes core product behavior
- relationship-heavy explainability becomes a first-class feature
- latency for graph traversals becomes a bottleneck

---

## Proposed microservices architecture

Responsibilities:

- unified API for web client
- personalized discovery queries
- parallel fan-out across catalog, trend, ranking, and explanation services
- aggregates recommendation results, trend summaries, and explanations

### 2. Entity Catalog Service

Responsibilities:

- canonical technology entities
- aliases and taxonomy
- category membership
- metadata such as language, framework type, maturity band

Storage:

- Postgres
- PGVector for semantic search over descriptions, tags, and summaries

### 3. Trend Signal Service

Responsibilities:

- ingest normalized historical signals from batch pipelines
- serve long-window metrics such as 1-year trend, 3-year momentum, and breakout score
- expose source-level confidence and freshness

Storage:

- Postgres trend tables
- Redis for hot windows and recent aggregates

### 4. Streaming Signal Service

Responsibilities:

- consume replayed or live-like events from Redpanda
- update short-window counters and freshness boosts
- compute “what changed recently” deltas

Inputs:

- `github_events`
- `hn_posts`
- `package_events`

### 5. Recommendation Service

Responsibilities:

- candidate generation
- feature assembly
- ranking and reranking
- intent-aware scoring
- diversified top-N selection

### 6. Graph / Adjacency Service

Responsibilities:

- dependency graph features
- neighboring skill and technology expansion
- ecosystem adjacency
- explanation paths

Responsibilities:

- tool-calls other services via gRPC
- answers comparison and “why” questions
- produces analyst-style summaries with evidence
- supports guided exploration workflows

### 8. Batch Ingestion and Feature Pipeline

Responsibilities:

- scheduled pulls from public datasets and snapshots
- entity normalization
- offline feature generation
- embedding generation
- training-set materialization
- offline evaluation jobs

Recommended runtime:

- Python jobs using Polars or DuckDB
- parquet outputs versioned by dataset date

### 9. Model Training and Evaluation Worker

Responsibilities:

- train ranking models on offline snapshots using **self-supervised labels** (no manual annotation required)
- produce model artifacts and feature statistics
- run offline metrics such as nDCG, recall\@k, diversity, and stability
- publish approved model versions to the recommendation service

**Personalization per user's portfolio:**

- user's browsing history (searches, clicks, saves) aggregated into a behavioral embedding vector
- behavioral embedding compared to candidate technology embeddings for skill-adjacency scoring
- ecosystem drift detection: if user shifts from backend Java to AI infra, recommendation weights adjust
- multi-session rolling profile builds across visits; recent sessions weighted higher
- intent mode (learn/compare/evaluate/monitor) inferred from behavior patterns shifts feature weights

## Internal communication model

### External API

- GraphQL federation for rich, user-facing discovery queries

### Internal API

- gRPC between services
- protobuf contracts for trend series, candidate sets, rank features, explanation evidence

### Why this mirrors the interview stack well

- same separation of discovery layer and internal ranking services
- same talking point around binary RPC for lower overhead and stricter contracts
- same place to show structured concurrency in the gateway

---

## Data model

### Core entities

- Technology
- Package
- Ecosystem
- Category
- Skill
- SignalSource
- TrendMetric
- RecommendationRequest
- UserIntentProfile
- ExplanationEvidence
- VisitorProfile
- VisitorSession
- SearchEvent
- ClickEvent

### Example graph-like edges

- TECHNOLOGY\_USES\_PACKAGE
- TECHNOLOGY\_IN\_CATEGORY
- TECHNOLOGY\_ADJACENT\_TO\_TECHNOLOGY
- PACKAGE\_DEPENDS\_ON\_PACKAGE
- SKILL\_RELEVANT\_TO\_TECHNOLOGY
- USER\_INTENT\_MATCHES\_CATEGORY

---

## User intent model

### Analytics-driven inputs

Build user understanding the way modern web analytics systems do, using lightweight first-party behavior signals instead of relying only on a questionnaire.

- anonymous visitor ID stored in a first-party cookie
- session ID with inactivity timeout
- search queries issued on the site
- clicked technologies, repos, packages, and comparison pages
- dwell time, return frequency, and recent navigation path
- saved watchlists or explicitly pinned interests
- optional explicit preferences such as stable vs frontier
- coarse client context such as device type, referrer, and timezone

### Derived profile features

From those events, build a rolling visitor profile:

- recurring domains of interest such as AI infra, platform engineering, databases, or developer tools
- inferred skill adjacency from repeated searches and clicks
- maturity preference such as durable vs cutting-edge
- ecosystem affinity such as Java, Python, Kubernetes, Cloudflare, or OSS tooling
- exploration mode such as learn, compare, evaluate, or monitor
- short-term session intent and longer-term multi-session profile

### Example analytics profile object

```json
{
  "visitorId": "v_9f3a2",
  "sessionId": "s_20260417_01",
  "recentSearches": ["vector database", "temporal vs airflow", "rust for platform engineering"],
  "recentClicks": ["Temporal", "Qdrant", "Rust"],
  "interestClusters": ["workflow orchestration", "databases", "systems languages"],
  "ecosystemAffinity": ["Java", "Kubernetes", "OCI"],
  "inferredMode": "compare",
  "maturityPreference": "durable_with_selective_frontier",
  "sessionFreshnessWindow": "7d"
}
```

### Minimal UI and Cloudflare integration

Use a small web UI with first-party analytics capture:

- Cloudflare Pages for the frontend
- Pages Functions as the edge BFF
- a first-party cookie for anonymous visitor identity
- event collection endpoint on the BFF for `search`, `click`, `view`, and `save`
- optional Cloudflare Turnstile if abuse protection is needed
- batched event forwarding to the backend over HTTPS or Kafka-compatible ingress

This keeps the MVP simple while making the recommender feel much more like a real product with session-aware personalization.

---

## Ranking feature ideas

### Global trend features

- 1y growth rate
- 3y CAGR proxy
- breakout score
- sustained momentum score
- discussion velocity
- package growth velocity

### Ecosystem health features

- contributor diversity
- release cadence
- issue closure velocity
- dependency centrality
- documentation coverage proxy
- version churn / instability

### Personalization features

- semantic similarity to user intent
- skill adjacency score
- learning curve estimate
- portability across domains
- deployability in user’s environment
- recent-search affinity score
- session-click affinity score
- return-visit persistence score

### Safety / realism features

- hype penalty
- volatility penalty
- abandoned-project penalty
- vendor-lock-in penalty

---

## Training and evaluation loop

### Offline training loop

Use a repeatable weekly or on-demand training cycle:

1. materialize a curated offline feature snapshot
2. generate training pairs or listwise ranking examples
3. train a lightweight ranker such as XGBoost or LightGBM
4. compare against heuristic and popularity-only baselines
5. publish only if the model improves both quality and stability

### Offline evaluation

Track:

- precision\@k / recall\@k
- nDCG for ranked technology suggestions
- diversity and novelty metrics
- calibration by user segment
- stability week over week
- drift sensitivity during replayed stream windows

### Online-style local evaluation

Even without production traffic, simulate product behavior with:

- saved benchmark intents
- replayed incoming event streams
- before/after recommendation comparisons
- agreement scoring on explanations and recommendation shifts
- replayed user sessions with search and click events

### Gold-label creation

Since public data alone does not give perfect labels, create benchmark tasks such as:

- "Given this profile, which 5 technologies were later judged most useful by experts?"
- "Which alternatives are most relevant under these constraints?"
- "Which rising projects later crossed a maturity threshold?"
- "Did the system react appropriately when a replayed signal spike occurred?"

## Same deep-technical interview talking points

### Virtual threads and structured concurrency

Use the gateway to parallelize calls to:

- catalog
- trend signal
- recommendation
- explanation evidence

### Context propagation challenge

Show how auth/tracing/security context must be bridged across virtual-thread forks.

### Generational ZGC

Stress ingest + ranking + explanation workloads together. Measure p99 latency and allocation behavior under load.

### Paved-road starter

Bundle:

- security defaults
- gRPC interceptors
- tracing
- Micrometer metrics
- resiliency defaults

### Observability

Dashboards:

- candidate generation latency
- ranking latency
- GraphQL field latency
- cache hit ratio
- ingestion freshness
- GC pause and allocation metrics
- session event ingestion rate
- personalization feature freshness

---

## MVP roadmap

### Phase 1: Runnable home-lab foundation

- entity catalog from GitHub metadata snapshot
- Stack Overflow survey ingestion
- Hacker News snapshot ingestion
- curated package ecosystem subset
- Postgres + PGVector + Redis setup
- GraphQL gateway and basic recommendation API
- heuristic candidate generation and ranking
- simple explanation page with source-backed reasoning

Deliverable:

- fully local batch-driven recommender with deterministic data

### Phase 2: Batch + stream hybrid MVP

- Redpanda-based simulated live streams
- GH Archive replay producer (historical GH Archive JSON slices replayed into Redpanda at configurable speed)
- HN replay producer (HN snapshot filtered to tech-relevant items, replayed chronologically)
- package download replay (historical PyPI/npm stats replayed as events)
- **Note:** All streaming data in the MVP comes from historical snapshots replayed as events — no live external API dependencies
- short-window freshness and breakout features
- recommendation refresh after replay windows
- dashboard showing how results shift under live-like input

Deliverable:

- local demo that shows recommendation drift and responsiveness

### Phase 3: Session-aware personalization MVP

- Cloudflare Pages frontend with minimal search UI
- Pages Functions event collector
- first-party cookie and session tracking
- `search`, `view`, `click`, and `save` event schema
- visitor profile materialization job
- session-aware ranking features and reranking

Deliverable:

- personalized recommendations based on behavioral history

### Phase 4: Learned ranking and evaluation

- embeddings with PGVector
- graph-based adjacency features
- offline training pipeline with XGBoost or LightGBM
- benchmark intent set
- offline evaluation reports
- model versioning and rollback-ready serving

Deliverable:

- measurable ranking improvements over heuristic baseline

### Phase 5: Product polish

- saved profiles and watchlists
- comparison workflows
- trend alerts
- richer explanation flows
- scenario planning such as "if I move from Java backend to AI infra"

Deliverable:

- portfolio-quality demo with strong interview story

## Best interview story

### Positioning

"I built a trend-aware technology recommendation engine that combines ten years of public ecosystem data with session-aware user behavior. The system uses GraphQL federation and gRPC for low-latency discovery, virtual threads for fan-out, ZGC for stable tail latency, first-party analytics for behavioral personalization, and Spring AI with structured output as an explanation/controller layer rather than putting an LLM in the hot ranking path."

### Why this lands well

- technically rich
- modern but not gimmicky
- easy to demo with real public data
- lets you talk about ranking systems, graph features, vector search, observability, analytics pipelines, and performance engineering in one coherent story

---

## Recommendation on the product direction

If the goal is interview strength plus practical buildability, this is the best v1 shape:

**Build TechPulse as a multi-stage technology recommender with intent-aware ranking, lightweight knowledge graph augmentation, and first-party session-aware personalization, while keeping the same Java/Gateway/gRPC/Virtual-Thread/ZGC/Spring-AI stack.**

That gives you a credible 2026 product and preserves nearly all of the original interview talking points.

