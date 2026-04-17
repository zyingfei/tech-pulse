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

