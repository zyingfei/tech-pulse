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

### F. Raw artifact governance

Artifacts:
- source run metadata
- raw source artifact path
- raw behavior event artifact path
- source URI
- payload format
- ingestion version
- row/event counts
- content hash/checksum
- derived snapshot lineage

For MVP, raw artifacts are versioned JSONL or Parquet files under `data/raw` or local/object storage paths. The control plane tracks source runs, artifact locations, row counts, checksums, and which curated/serving snapshots were derived from them. Iceberg, Hudi, and Delta are future upgrade paths, not MVP requirements.

Workflows:
- register source run
- register artifact with checksum and row count
- link artifact to derived curated/serving snapshots
- query lineage: which serving projections came from this source run?

## 6.2 Control-plane consistency model

Recommended model:
- **Data plane is eventually consistent with the control plane**.
- Publishing is versioned.
- Active pointers determine what is currently served.

Examples:
- `active_entity_snapshot_version`
- `active_feature_snapshot_version`
- `active_profile_snapshot_version`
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
