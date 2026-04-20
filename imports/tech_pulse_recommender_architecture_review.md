> Source date: 2026-04-20

# TechPulse Recommender Architecture Review

## Overall verdict

Approve the architecture.

This version is much better because it shifts the project from “add columns + tweak weights” toward a real recommender-platform shape:

```text
raw parquet lake
  -> normalized entity_feature table
  -> feature snapshots
  -> LinearScorer now
  -> evaluation_report
  -> surface routing
  -> learned ranker later only after event data exists
```

It correctly copies the shape of mature open-source recommender/ML platforms without prematurely deploying the full tools:

```text
Feast-ish feature store
MLflow-ish model/eval registry
Merlin-ish retrieve → feature → score flow
Microsoft Recommenders / RecBole-ish offline evaluation
custom lightweight implementation
```

The plan also fixes the previous overreach by deferring ONNX / learned ranking until real user-event data exists. That is the right call. A learned ranker trained on synthetic labels would mostly reproduce the heuristic with more complexity.

## What looks strong

### 1. Correct platform framing

The plan now focuses on platform data products rather than endpoint-specific patches:

```text
Feature platform
Evaluation
Surface unification
Feedback/event dataset
Learned ranker later
```

That order is healthy. First build measured features, then build the ruler, then unify serving, then collect training data, then learn.

### 2. `entity_feature` is the right central abstraction

The proposed table:

```sql
entity_feature (
  tech_id,
  snapshot_ver,
  feature_name,
  source_key,
  value,
  confidence,
  computed_at
)
```

is much better than adding more columns to `trend_summary` or keeping separate tables for every feature source.

Including `source_key` in the primary key is a good decision. It allows storing source-specific and composite features together:

```text
growth_7d from hn_mentions
growth_7d from github_commits
growth_7d from composite
pagerank from graph
```

without schema churn or awkward feature-name mangling.

### 3. Raw value and confidence are separated

The hard rule is important:

```text
value = raw measured signal
confidence = evidence strength
```

The pipeline should not pre-multiply them. Ranking policy or the scorer should decide how to combine value and confidence.

This keeps features debuggable and makes evaluation much easier.

### 4. LinearScorer first, ONNX later

This is the right implementation sequence.

Keep `LinearScorer` now. Defer `OnnxScorer`, `train_ranker.py`, and model-serving complexity until real user-event data exists.

Before interaction labels exist, a learned model mostly learns the current heuristic. That proves plumbing but not quality.

### 5. Evaluation is first-class

Adding `evaluation_report` and `evaluate_ranking.py` is essential. This is the difference between tuning by curl output and operating a real recommender platform.

Evaluation should become the gate for:

```text
feature formula changes
ranking policy changes
candidate provider changes
future model promotion
```

### 6. Surface unification is the right serving direction

`TrendingNowDatafetcher` should not own a ranking formula. It should delegate to RecommendationService with:

```text
surface = trending_now
```

Then `discover`, `trending_now`, `related`, and `search` become surfaces over the same recommendation platform rather than separate ranking islands.

## Requested adjustments

### 1. Add an explicit active feature snapshot pointer

Avoid this pattern for serving:

```sql
snapshot_ver = (SELECT MAX(snapshot_ver) FROM entity_feature)
```

That recreates the “latest row wins” problem.

Add something like:

```sql
CREATE TABLE active_feature_snapshot (
  surface TEXT NOT NULL,
  snapshot_ver TEXT NOT NULL,
  feature_set_version TEXT NOT NULL,
  activated_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
  activated_by TEXT,
  evaluation_report_id TEXT,
  PRIMARY KEY (surface)
);
```

Serving should read the promoted active snapshot, not the newest written snapshot.

This matters because evaluation and promotion are part of the architecture. A failed or experimental pipeline run should not become active just because it wrote newer rows.

### 2. Include `feature_set_version` in `entity_feature` or validate it explicitly

`feature_name` is currently free-form text. Since the project already has `feature_set` and `feature_definition`, feature rows should be traceable to a feature contract.

Suggested shape:

```sql
entity_feature (
  tech_id,
  snapshot_ver,
  feature_set_version,
  feature_name,
  source_key,
  value,
  confidence,
  computed_at
)
```

At minimum, validate that each `feature_name` exists in `feature_definition` for the active feature set.

### 3. Make `evaluation_report` capture the whole ranking context

A recommendation result depends on more than a policy. It depends on:

```text
feature snapshot
ranking policy
candidate provider configuration
surface
model version, later
```

So `evaluation_report` should include:

```sql
evaluation_report (
  id,
  feature_snapshot_ver,
  feature_set_ver,
  policy_version,
  candidate_config_version,
  model_id,
  surface,
  metrics,
  top_k_snapshot,
  baseline_id,
  created_at
)
```

Otherwise it will be hard to know whether a ranking change came from feature computation, candidate generation, or weights.

### 4. Treat `trend_summary_v` as compatibility only

The backward-compatible view is useful, but it should not become the new long-term contract.

Long-term, serving should read from:

```text
entity_feature
or an explicit serving projection derived from entity_feature
```

The view is a migration bridge, not the source of truth.

### 5. Make confidence gating policy-driven eventually

This default is reasonable:

```java
score * (0.3 + 0.7 * confidence)
```

but it should not be hardcoded forever.

Longer term, it should live in ranking policy metadata, for example:

```json
{
  "weights": { ... },
  "confidenceGating": {
    "enabled": true,
    "floor": 0.3,
    "scale": 0.7
  }
}
```

For MVP, hardcoding the default is acceptable as long as the design leaves room to move it into policy.

## Suggested implementation order

### Step 1: Feature platform

Implement:

```text
V5 migration:
  entity_feature
  evaluation_report
  active_feature_snapshot
  surface column on ranking_policy
  MLflow-style model_registry fields
  feature_set v2

Pipeline:
  compute_trend_features -> entity_feature
  compute_graph_features -> entity_feature
  no confidence baking

Recommendation:
  TechFeatureQueryService reads entity_feature
  Scorer interface
  LinearScorer
  RankingOrchestrator
```

Do not add ONNX yet.

### Step 2: Evaluation

Implement:

```text
evaluate_ranking.py
evaluation_report insert
run_feature_jobs.py integration
basic policy/snapshot comparison
```

Metrics should include:

```text
coverage
empty result rate
duplicate rate
confidence coverage
category diversity
source distribution
fallback ratio
top-k stability
NDCG@10 later when labels exist
```

### Step 3: Surface unification

Implement:

```text
surface field in recommendation proto
surface-aware policy lookup
surface-aware candidate routing
TrendingNowDatafetcher delegates to RecommendationService
```

After this, `trending_now`, `discover`, `related`, and `search` should all route through the same recommendation platform.

### Step 4: Feedback/event dataset

Defer until analytics has enough real data.

Later, derive:

```text
query -> tech labels
co-click graph
session affinity
negative impressions
event-derived entity features
```

### Step 5: Learned ranker

Only after real interaction data exists:

```text
export_training_data.py
train_ranker.py
LightGBM / XGBoost
ONNX export
model_registry_entry promotion
OnnxScorer
LinearScorer fallback
```

## Final review comment

This architecture is the right direction.

I agree with:

```text
entity_feature as the canonical feature store
source_key in the primary key
raw value and confidence stored separately
LinearScorer now, ONNX deferred
evaluation before learned ranking
TrendingNow delegating to RecommendationService
copying Feast / MLflow / Recommenders / Merlin shapes without deploying the full tools
```

The main required change is to avoid implicit latest-snapshot serving. Add active snapshot promotion so online serving reads evaluated/promoted feature snapshots rather than `MAX(snapshot_ver)`.

With that adjustment, this becomes a credible mini recommender platform rather than a school-project ranker.

