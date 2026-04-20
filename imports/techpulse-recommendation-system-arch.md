> Source date: 2026-04-20

# TechPulse Recommender Platform Refactoring Plan

## Context

TechPulse has the skeleton of a recommender — `CandidateProvider`, `HeuristicRanker`, `FeatureRegistryQueryService`, versioned `ranking_policy`, `model_registry_entry`, ONNX Runtime in the dependency catalog. The problems:

1. **`trend_summary` is a flat mutable table pretending to be a feature store.** Three hardcoded score columns, no window dimension, no source dimension, confidence baked into scores at write time.
2. **`TrendingNowDatafetcher` owns its own ranking formula** instead of delegating to `RecommendationService`.
3. **No evaluation artifact.** Ranking policy changes are validated by eyeballing.

**Design philosophy: copy open-source platform shapes, don't deploy the tools.**

| Big platform concept | Open-source reference | TechPulse equivalent |
|---|---|---|
| Feature store | Feast (entity, FeatureView, FeatureService, offline/online split) | `entity_feature` table + `feature_set`/`feature_definition` + per-surface feature services |
| Model registry | MLflow (model_name, version, artifact_uri, aliases, metrics, lineage) | `model_registry_entry` with MLflow-style fields |
| Derived serving store | LinkedIn Venice (batch → serving projection → low-latency reads) | Parquet lake → Postgres/Redis/Meili projections |
| Evaluation | Microsoft Recommenders / RecBole (metrics, baselines, replay) | `evaluation_report` table + offline eval script |
| Recommender workflow | NVIDIA Merlin (retrieval → filter → rank → rerank) | CandidateProvider → Scorer pipeline |
| Model serving | KServe (Kubernetes-native inference) | Embedded ONNX Runtime (later; LinearScorer now) |

**Approach: clean-slate reimport.** The pipeline caches raw parquet files and can rebuild Postgres via `load_postgres.py --force`. No incremental ALTER TABLE — redesign schema, re-run pipeline, data rebuilds. Parquet lake is source of truth; Postgres is a serving projection.

**Hard rule: `value` = raw measured signal, `confidence` = evidence strength.** The pipeline never multiplies them. Only the ranker combines them.

## Target Architecture

```
                    RAW DATA LAKE (parquet)                    CONTROL PLANE (Postgres)
┌──────────────────────────────────────────┐    ┌─────────────────────────────────────────────┐
│ data/                                    │    │ feature_set, feature_definition,             │
│   tech_entities_wikidata.parquet         │    │ ranking_policy (per-surface),                │
│   technologies.parquet                   │    │ model_registry_entry (MLflow-style),         │
│   discussion_signals.parquet             │    │ evaluation_report                            │
│   gh_archive_events.parquet              │    └───────────────┬─────────────────────────────┘
│   package_metadata.parquet               │                    │
│   edges/*.parquet                        │                    │ config
└─────────────┬────────────────────────────┘                    │
              │ pipeline rebuild                                │
              ▼                                                 ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│  FEATURE STORE (Postgres — Feast-inspired)                                   │
│                                                                              │
│  entity_feature  (tech_id, snapshot_ver, feature_name, source_key,           │
│                   value, confidence)                                          │
│                   ↑ normalized, versioned, all features in one table          │
│                                                                              │
│  trend_summary_v (VIEW — backward compat for GraphQL TrendSummary)           │
└──────────────────────────┬───────────────────────────────────────────────────┘
                           │
                           ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│  RECOMMENDATION SERVICE (Merlin-inspired: retrieve → filter → rank)          │
│                                                                              │
│  ┌──────────────┐   ┌──────────────┐   ┌──────────────┐                    │
│  │ Candidate    │──▶│ Feature      │──▶│ LinearScorer │                    │
│  │ Providers    │   │ Assembly     │   │ (now)        │                    │
│  │ (per surface)│   │              │   │              │                    │
│  └──────────────┘   └──────────────┘   │ OnnxScorer   │                    │
│                                        │ (when data   │                    │
│                                        │  exists)     │                    │
│                                        └──────────────┘                    │
│                                                                              │
│  Surface routing: trending_now | discover | related | search                 │
└──────────────────────────────────────────────────────────────────────────────┘
         ▲                              ▲
         │                              │
  TrendingNowDatafetcher ──────────▶ DiscoverTechnologies(surface="trending_now")
  DiscoverDatafetcher ─────────────▶ DiscoverTechnologies(surface="discover")
```

---

## Step 1: Feature Platform (entity_feature + LinearScorer)

### 1a. `entity_feature` table (Feast-inspired)

**File:** `services/entity-catalog/src/main/resources/db/migration/V5__Recommender_Platform.sql`

```sql
CREATE TABLE entity_feature (
    tech_id         TEXT NOT NULL REFERENCES technology(id) ON DELETE CASCADE,
    snapshot_ver    TEXT NOT NULL,
    feature_name    TEXT NOT NULL,       -- 'growth_7d', 'growth_30d', 'growth_90d',
                                         -- 'momentum_30d', 'breakout_7d', 'pagerank',
                                         -- 'bridge_score', 'community_size', ...
    source_key      TEXT NOT NULL,       -- 'github_commits', 'hn_mentions', 'composite', 'graph'
    value           FLOAT NOT NULL DEFAULT 0.0,
    confidence      FLOAT NOT NULL DEFAULT 1.0,  -- per-feature evidence strength
    computed_at     TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tech_id, snapshot_ver, feature_name, source_key)
);

CREATE INDEX idx_ef_snapshot ON entity_feature(snapshot_ver);
CREATE INDEX idx_ef_tech ON entity_feature(tech_id);
```

**Why `source_key` in the PK:** Stores source-specific features alongside composites without name mangling:

```
(redis, snap-1, growth_7d, hn_mentions,      0.82, 0.9)
(redis, snap-1, growth_7d, github_commits,   0.45, 0.95)
(redis, snap-1, growth_7d, composite,        0.63, 0.92)
(redis, snap-1, pagerank,  graph,            0.71, 1.0)
```

The ranker consumes `source_key='composite'` (and `'graph'`) rows by default. Source-specific rows are for debugging, evaluation, and future per-source models.

### 1b. Backward-compat view for `TrendServiceImpl`

```sql
CREATE VIEW trend_summary_v AS
SELECT tech_id,
       MAX(CASE WHEN feature_name = 'growth_90d' THEN value END) AS growth_score,
       MAX(CASE WHEN feature_name = 'momentum_90d' THEN value END) AS momentum_score,
       MAX(CASE WHEN feature_name = 'breakout_90d' THEN value END) AS breakout_score,
       MAX(CASE WHEN feature_name = 'confidence' THEN value END) AS confidence,
       MAX(computed_at) AS last_updated
FROM entity_feature
WHERE snapshot_ver = (SELECT MAX(snapshot_ver) FROM entity_feature)
  AND source_key = 'composite'
GROUP BY tech_id;
```

### 1c. `ranking_policy` surface column + evaluation_report + model_registry_entry updates

Same migration file (`V5__Recommender_Platform.sql`):

```sql
ALTER TABLE ranking_policy ADD COLUMN IF NOT EXISTS surface TEXT;

-- MLflow-inspired model registry fields
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS alias TEXT;          -- 'champion', 'candidate', 'archived'
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS training_run_id TEXT;
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS feature_snapshot_ver TEXT;
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS evaluation_report_id TEXT;

CREATE TABLE evaluation_report (
    id              TEXT PRIMARY KEY,
    model_id        TEXT,
    policy_version  TEXT,
    feature_set_ver TEXT NOT NULL,
    surface         TEXT,
    metrics         JSONB NOT NULL,    -- coverage, confidence_coverage, category_diversity, etc.
    top_k_snapshot  JSONB,             -- top-10 entity_ids for diffing
    baseline_id     TEXT REFERENCES evaluation_report(id),
    created_at      TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

-- Feature set v2: multi-window features
INSERT INTO feature_set (version, description) VALUES
('v2', 'Multi-window trend features + graph features + confidence');
-- feature_definition rows for v2 (growth_7d, growth_30d, growth_90d, etc.)
```

### 1d. Pipeline writes to `entity_feature`

**`compute_trend_features.py`** — multi-window computation:

```python
WINDOWS = [7, 30, 90]
SOURCES = ['github_commits', 'hn_mentions', 'composite']

for window in WINDOWS:
    for tech_id in tech_ids:
        for source in SOURCES:
            raw = compute_window_features(tech_df, tech_id, window, source)
            for metric in ['growth', 'momentum', 'breakout']:
                rows.append({
                    'tech_id': tech_id,
                    'snapshot_ver': snapshot_ver,
                    'feature_name': f'{metric}_{window}d',
                    'source_key': source,
                    'value': raw[metric],              # RAW signal, never multiplied by confidence
                    'confidence': raw['confidence'],   # evidence strength, always separate
                })
```

**`compute_graph_features.py`** — write to `entity_feature` instead of `tech_graph_feature`:

```python
rows.append({
    'tech_id': tech_id,
    'snapshot_ver': snapshot_ver,
    'feature_name': 'pagerank',
    'source_key': 'graph',
    'value': pagerank_score,        # raw score
    'confidence': 1.0,              # graph features are deterministic
})
```

**Delete the `merge_scores` confidence baking.** `merge_scores` currently does `growth * confidence` — that multiplication is removed. The pipeline write layer enforces the raw value / confidence separation.

### 1e. `TechFeatureQueryService` reads from `entity_feature`

```sql
SELECT feature_name, value, confidence
FROM entity_feature
WHERE tech_id IN (:ids)
  AND snapshot_ver = (SELECT MAX(snapshot_ver) FROM entity_feature)
  AND source_key IN ('composite', 'graph')
```

For debug/explainability, a second query fetches all `source_key` values to show per-source breakdown.

### 1f. `LinearScorer` — extract from current `HeuristicRanker`

New `Scorer` interface:
```java
public interface Scorer {
    ScoredResult score(List<String> entityIds, Map<String, Map<String, Double>> features, boolean debug);
}
```

`LinearScorer` = current `computeScore` logic from `HeuristicRanker`, reading weights from `ranking_policy`.

`HeuristicRanker` becomes `RankingOrchestrator` that uses `Scorer` interface:
```java
@Component
public class RankingOrchestrator {
    private final Scorer scorer;   // LinearScorer now; OnnxScorer later when data exists

    public RankResult rank(List<String> entityIds, int limit, boolean debug, String sessionId, String surface) {
        // 1. Load features from entity_feature
        // 2. Score via Scorer
        // 3. Apply confidence gating: score * (0.3 + 0.7 * confidence)
        // 4. Sort, limit, build Recommendation protos
    }
}
```

**Files:**
- `services/entity-catalog/.../V5__Recommender_Platform.sql` — entity_feature, evaluation_report, ranking_policy surface, model_registry_entry MLflow fields, feature_set v2
- `pipeline/src/compute_trend_features.py` — multi-window → entity_feature, stop baking confidence
- `pipeline/src/compute_graph_features.py` — write to entity_feature
- `services/recommendation/.../ranking/Scorer.java` — new interface
- `services/recommendation/.../ranking/LinearScorer.java` — extracted from HeuristicRanker
- `services/recommendation/.../ranking/RankingOrchestrator.java` — refactor of HeuristicRanker
- `services/recommendation/.../ranking/TechFeatureQueryService.java` — read from entity_feature

---

## Step 2: Evaluation (the ruler)

Build evaluation **before** any ranking changes, so we have a baseline to compare against.

### 2a. `pipeline/src/evaluate_ranking.py`

Inputs: a policy version (or "active"), a feature snapshot version, a surface.

Computes (inspired by Microsoft Recommenders / RecBole metric suites):
- **coverage** — fraction of entities with non-zero score
- **confidence_coverage** — fraction of top-K with confidence > 0.5
- **empty_result_rate** — fraction of simulated surface queries returning < limit results
- **category_diversity** — entropy of category distribution in top-K
- **source_distribution** — how many distinct source_keys contribute
- **fallback_ratio** — fraction using quality-score fallback
- **top_k_stability** — Jaccard similarity vs. previous eval report (via `baseline_id`)
- **NDCG@10** — when user interaction labels exist (Step 4+)

Writes `evaluation_report` row. Prints pass/fail summary.

### 2b. Integration into `run_feature_jobs.py`

After graph + trend feature jobs succeed, run `evaluate_ranking.py`. If key metrics regress beyond configurable thresholds, exit non-zero → pipeline fails visibly.

Pipeline order: graph features → trend features → evaluate → done.

**Files:**
- `pipeline/src/evaluate_ranking.py` — new
- `pipeline/src/run_feature_jobs.py` — add evaluation step after feature computation

---

## Step 3: Surface Unification

### 3a. Proto change

**File:** `proto/src/main/proto/techpulse/recommendation.proto`

```protobuf
string surface = 11;  // "trending_now", "discover", "related", "search"
```

### 3b. Surface-aware policy resolution

**File:** `services/recommendation/.../ranking/RankingPolicyQueryService.java`

`findPolicyForSurface(String surface)` looks up `ranking_policy` rows with surface match, falls back to global active policy (surface IS NULL).

Seed data in V5 migration:
```sql
INSERT INTO ranking_policy (version, feature_set_version, weights, is_active, surface) VALUES
('trending-now-v1', 'v2', '{ "breakout_7d": 0.25, "momentum_7d": 0.25, "growth_7d": 0.20, ... }', TRUE, 'trending_now');
```

### 3c. Surface-aware candidate routing

**File:** `services/recommendation/.../grpc/RecommendationServiceImpl.java`

- `trending_now` → `TrendingCandidateProvider` only, 4× candidate pool
- `related` → `GraphNeighborCandidateProvider` primary
- `discover` / default → all providers (current behavior)

### 3d. TrendingNowDatafetcher delegation

**File:** `services/gateway/.../datafetchers/TrendingNowDatafetcher.java`

Replace 230-line custom ranking with:
1. Build `DiscoverTechnologiesRequest` with `surface="trending_now"`, category filter, limit
2. Call `RecommendationService.DiscoverTechnologies`
3. Map response to `TrendingNowResult` / `TrendingTech` GraphQL types

The hardcoded `0.4*growth + 0.4*momentum + 0.2*breakout` becomes a `ranking_policy` row.

**Files:**
- `proto/.../techpulse/recommendation.proto` — add surface field
- `services/recommendation/.../ranking/RankingPolicyQueryService.java` — surface-aware lookup
- `services/recommendation/.../grpc/RecommendationServiceImpl.java` — surface routing
- `services/gateway/.../datafetchers/TrendingNowDatafetcher.java` — delegate

---

## Step 4: Feedback/Event Dataset (deferred — prerequisite for learned ranking)

When real user interaction data exists (search, impression, click, view, compare, session transition):

- `pipeline/src/export_training_data.py` — join `UserEventEnvelope` data with `entity_feature` snapshots, produce training Parquet: `(query, entity_id, features..., label)`
- Compute event-derived features: co-click graph, query-tech pairs, session affinity, negative impressions
- Write event-derived features to `entity_feature`

**Not built now.** This is the data prerequisite for Step 5.

---

## Step 5: Learned Ranker (deferred — only when data exists)

When sufficient user event data has accumulated:

- `pipeline/src/train_ranker.py` — LightGBM/XGBoost → ONNX export
- Register model in `model_registry_entry` (MLflow-style: candidate → evaluation → champion promotion)
- `OnnxScorer` implementation in recommendation service (ONNX Runtime already in deps catalog)
- `RankingOrchestrator` tries `OnnxScorer`, falls back to `LinearScorer`
- Add `implementation(libs.onnxruntime)` to recommendation `build.gradle.kts`

**Why defer:** Before real user interaction data, a learned ranker mostly learns the heuristic. That proves plumbing but not recommendation quality. Steps 1-3 give us the platform; Steps 4-5 happen when data justifies them.

---

## Implementation Order

```mermaid
graph TD
    subgraph "Step 1: Feature Platform"
        A1[V5 migration: entity_feature + evaluation_report + surface + model_registry] --> A2[compute_trend_features.py: multi-window → entity_feature]
        A1 --> A3[compute_graph_features.py: → entity_feature]
        A1 --> A4[TechFeatureQueryService: read entity_feature]
        A4 --> A5[Scorer interface + LinearScorer + RankingOrchestrator]
    end

    subgraph "Step 2: Evaluation"
        B1[evaluate_ranking.py] --> B2[run_feature_jobs.py: integrate eval]
    end

    subgraph "Step 3: Surface Unification"
        C1[proto: add surface field] --> C2[RankingPolicyQueryService: surface-aware]
        C2 --> C3[RecommendationServiceImpl: surface routing]
        C3 --> C4[TrendingNowDatafetcher: delegate]
    end

    A2 --> B1
    A3 --> B1
    A5 --> C2
    B2 --> D[Integration test: pipeline → serve → evaluate]
    C4 --> D
```

## Critical Files

| File | Change |
|------|--------|
| `services/entity-catalog/.../V5__Recommender_Platform.sql` | New: entity_feature, evaluation_report, surface on ranking_policy, model_registry MLflow fields, feature_set v2 |
| `pipeline/src/compute_trend_features.py` | Multi-window → entity_feature, stop baking confidence |
| `pipeline/src/compute_graph_features.py` | Write to entity_feature |
| `pipeline/src/evaluate_ranking.py` | New: offline evaluation metrics (Recommenders/RecBole-inspired) |
| `pipeline/src/run_feature_jobs.py` | Add evaluation step |
| `services/recommendation/.../ranking/Scorer.java` | New: scorer interface |
| `services/recommendation/.../ranking/LinearScorer.java` | New: extracted from HeuristicRanker |
| `services/recommendation/.../ranking/RankingOrchestrator.java` | Refactor of HeuristicRanker |
| `services/recommendation/.../ranking/TechFeatureQueryService.java` | Read from entity_feature |
| `services/recommendation/.../ranking/RankingPolicyQueryService.java` | Surface-aware lookup |
| `services/recommendation/.../grpc/RecommendationServiceImpl.java` | Surface routing |
| `proto/.../techpulse/recommendation.proto` | Add surface field |
| `services/gateway/.../TrendingNowDatafetcher.java` | Delegate to RecommendationService |

## What's Deferred (explicitly)

| Deferred | Why | When |
|---|---|---|
| `train_ranker.py` / ONNX scorer | No user interaction data → learned ranker just learns the heuristic | After event data accumulates (Step 4-5) |
| `export_training_data.py` | Needs user event volume | After feedback loop is live |
| ONNX Runtime in serving | Not needed until model exists | Step 5 |
| Actual Feast deployment | Custom table is sufficient at this scale | If feature logic grows unmanageable |
| Actual MLflow | Custom fields on model_registry_entry suffice | If model iteration velocity demands it |
| KServe | Embedded scoring is simpler | If model serving becomes independently complex |
| RecBole/TorchRec/Merlin | Architecture references only | If GPU-scale recommender work begins |

## Verification

1. **Full pipeline reimport:** `PIPELINE_FORCE=1 python prefect_pipeline.py` — all stages pass, `entity_feature` populated with multi-window features.
2. **Eval report:** `evaluate_ranking.py` produces metrics — coverage > 0.8, category diversity entropy > 1.0.
3. **LinearScorer:** recommendation service starts, loads features from `entity_feature`, scores via LinearScorer with confidence gating.
4. **Surface routing:** `TrendingNow` GraphQL query returns results ranked by the `trending_now` surface policy, not the hardcoded gateway formula.
5. **Existing tests pass:** `./gradlew :gateway:test :recommendation:test` — `TrendingNowGraphQlTest`, `HeuristicRankerTest`, `FeatureRegistryQueryServiceTest` all green (with test updates for new interfaces).
6. **Proto compat:** `./gradlew :proto:build` — additive `surface` field, no breaking changes.