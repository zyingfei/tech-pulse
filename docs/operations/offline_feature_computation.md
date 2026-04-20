> Source date: 2026-04-19

# Offline Feature Computation

This document covers the batch jobs that compute ranking features for the TechPulse recommendation engine.

## Overview

Two offline jobs produce feature values that the `RecommendationService` reads at query time:

| Job | Script | Features | Target table |
|-----|--------|----------|-------------|
| Graph | `compute_graph_features.py` | `pagerank`, `bridge_score`, `community_size` | `tech_graph_feature` |
| Trend | `compute_trend_features.py` | `growth_score`, `momentum_score`, `breakout_score` | `trend_summary` |

The orchestrator (`run_feature_jobs.py`) coordinates both jobs, enforces idempotency, and registers a versioned `feature_snapshot` row that downstream services can reference.

## Feature Contract

Feature names, types, and ordering are controlled by the `feature_definition` table (part of the entity-catalog schema). The offline jobs **never hard-code feature order** — they write by name and the `FeatureRegistryQueryService` in the recommendation service reads the ordered contract at runtime.

Current active feature set (`v1`):

| Order | Feature | Source | Owner |
|-------|---------|--------|-------|
| 1 | `pagerank` | `tech_graph_feature` | offline_feature |
| 2 | `bridge_score` | `tech_graph_feature` | offline_feature |
| 3 | `community_size` | `tech_graph_feature` | offline_feature |
| 4 | `growth_score` | `trend_summary` | recommendation |
| 5 | `momentum_score` | `trend_summary` | recommendation |
| 6 | `breakout_score` | `trend_summary` | recommendation |
| 7 | `freshness_score` | `technology.quality_score` (proxy) | recommendation |
| 8 | `semantic_similarity` | per-query (not offline) | recommendation |

## Running the Jobs

### Prerequisites

```bash
# Install dependencies (uv recommended)
cd pipeline
uv sync

# Set DB connection
export DATABASE_URL=postgresql://techpulse:techpulse@localhost:5432/techpulse
```

### Full run (both jobs)

```bash
uv run python pipeline/src/run_feature_jobs.py
```

This generates a `features-<timestamp>` snapshot version automatically.

### Explicit version (for scheduled/reproducible runs)

```bash
uv run python pipeline/src/run_feature_jobs.py --snapshot-ver features-2026-04-19
```

### Individual jobs

```bash
uv run python pipeline/src/run_feature_jobs.py --jobs graph
uv run python pipeline/src/run_feature_jobs.py --jobs trend --window-days 30
```

### Dry run (validate without writing to DB)

```bash
uv run python pipeline/src/run_feature_jobs.py --dry-run
```

Parquet files are still written to `data/features/` in dry-run mode.

## Idempotency

The orchestrator checks whether a `feature_snapshot` row already exists for the requested `--snapshot-ver` before running. Re-running with the same version is a no-op unless `--force` is passed.

Individual job scripts (`compute_graph_features.py`, `compute_trend_features.py`) use `ON CONFLICT ... DO UPDATE` for all upserts — safe to run multiple times.

## Output Artifacts

| Artifact | Location | Purpose |
|---------|---------|--------|
| Parquet (graph) | `data/features/graph_features_{ver}.parquet` | Audit / re-import |
| Parquet (trend) | `data/features/trend_features_{ver}.parquet` | Audit / re-import |
| DB row | `tech_graph_feature` | Live serving by RecommendationService |
| DB row | `trend_summary` | Live serving by RecommendationService |
| DB row | `feature_snapshot` | Version lineage tracking |

## Graph Feature Details

The graph job builds an undirected weighted graph from `tech_adjacency`:

- **PageRank** (`alpha=0.85`, weight-aware) — normalized to [0, 1] by dividing by the max across all nodes.
- **Bridge score** — normalized betweenness centrality (already [0, 1] in NetworkX). High values indicate nodes that connect otherwise-separate clusters.
- **Community size** — Louvain community partitioning (falls back to greedy modularity if the Louvain implementation is unavailable). Value is the number of nodes in the community the entity belongs to.

Technologies that appear in `technology` but have no edges in `tech_adjacency` (isolated nodes) receive 0.0 for all graph features.

## Trend Feature Details

The trend job reads from `trend_metric` (time-series signals) over a configurable lookback window (default: 90 days):

- **growth_score** — Z-score of the most recent aggregate day vs. the entity's history, rescaled to [0, 1].
- **momentum_score** — Sigmoid of the linear regression slope over the window; > 0.5 means positive trend.
- **breakout_score** — Non-zero only when the Z-score exceeds 1.5 (roughly the 93rd percentile of a normal distribution). Scaled to [0, 1].

When `trend_metric` has no rows (local dev / before ingestion runs), scores fall back to `technology.quality_score` as a proxy.

## Scheduling

The feature jobs are designed to run on a daily schedule. A suggested cron:

```
# Daily at 02:00 UTC
0 2 * * * cd /opt/techpulse && DATABASE_URL=... uv run python pipeline/src/run_feature_jobs.py
```

## Testing

Unit tests cover all pure-computation logic without a database:

```bash
cd pipeline
uv run --with pytest pytest tests/ -v
```
