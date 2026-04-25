# Changelog

This changelog is generated from the `main` branch history and grouped by
commit date so future updates can append the next day-sized slice without
re-summarizing earlier work.

**Cutoff:** 2026-04-24, `main` at `229a8e2`

## 2026-04-24

- Prepared the Cloudflare alpha edge path: remotely managed `cloudflared`
  tunnel wiring, Workers VPC gateway setup, Cloudflare Access Pages backend
  mode, metrics listener restoration, and cluster-DNS routing for the Workers
  VPC gateway.
- Tightened alpha deployment configuration by aligning `MEILI_MASTER_KEY`
  propagation across pipeline jobs, Meilisearch, gateway, and admin-triggered
  Kubernetes jobs.
- Expanded and hardened entity recall: curated technology seed coverage grew
  from 37 to 100 entities, seed quality checks were raised, duplicate seed
  canonicals reuse existing `tech_id` values, and alias skips now fail loudly.
- Added local classifier bake-off and offline sweep harnesses for the bridge
  filter and `MentionClassifier`, backed by locked regression fixtures.
- Documented the entity-linking architecture from mention extraction through
  candidates and anchor selection.
- Reduced noisy browser-companion results by relaxing article sanity only where
  appropriate, requiring positive tech signal for bridge matches, and raising
  the bridge tech-relevance floor.
- Added an end-to-end tracing smoke script with actionable diagnostics and
  fixed OpenTelemetry collector/image/span bridging issues.
- Temporarily disabled main branch actions while alpha infrastructure work was
  being stabilized.

## 2026-04-23

- Built out the browser companion quality and entity-linking stack: quality
  diagnostics, anchor-level judging, HN regression fixtures, Meilisearch plus
  Aho-Corasick extraction, dense text-to-entity retrieval, NER sidecar shadow
  mode, corroboration scoring, graph co-occurrence reranking, provenance
  tooltips, and debug candidate-source attribution.
- Added alias-governance policy across catalog, gateway, browser suggestions,
  and recommendation responses, including body-match controls for short
  canonicals and source-derived alias enrichment.
- Established the alpha security perimeter with Cloudflare Access, internal
  service JWTs, extension auth, device posture rules, Terraform-managed Access
  and Tunnel resources, and observability support.
- Improved alpha deployment behavior with a Meilisearch k3s manifest and faster
  alias-dictionary refresh.
- Started POC-1 curated technology seeding for top tech brands.

## 2026-04-22

- Split snapshot and trend signals, added HN slicing, coverage gates,
  engagement labels, and multi-slice data-quality evaluation.
- Added browser companion MVP and Active/Shadow integration: sidepanel
  extension, backend facade subset, real Chrome messaging, grouped panels,
  sanity filtering, list-page shape guards, and architecture docs.
- Improved frontend usability with version comparison and theme refinements.
- Added Claude Code review workflow support and documented the test/evaluation
  progression.
- Stabilized alpha verification coverage and fixed discovery/search ranking
  issues around phantom provenance.

## 2026-04-21

- Added ML ranking infrastructure: ONNX scorer plumbing, linear-scorer
  distillation, engagement ranker labels, LightGBM training, item embeddings,
  pgvector ANN support, shadow evaluation, model promotion, Stage 6 pipeline
  wiring, and NDCG metrics.
- Closed backend data gaps across catalog, pipeline, and insight services.
- Added analytics persistence with Prometheus/Grafana visibility.
- Documented macOS Docker Compose deployment and frontend proxy support.

## 2026-04-20

- Brought the non-local k3s integration path forward with deployable pipeline
  jobs, admin service wiring, parallel image builds, registry caching, and
  longer monitoring for force re-ingest runs.
- Fixed a broad batch of data-quality and API issues around entity duplication,
  maturity classification, trend windows, Meilisearch search quality, nullable
  date windows, and Kubernetes smoke assertions.
- Added admin and pipeline controls for forced runs, pipeline log retrieval,
  partial-stage triggers, durable source-data cache, shared cache, Wikidata QID
  overhaul, and self-auditing source health.
- Improved pipeline performance and robustness with vectorized entity matching,
  pure-Polars transforms, phrase-regex batching, timestamp normalization,
  Wikidata query splitting, deduplicated upserts, and lower memory pressure.
- Added the recommender-platform base: feature-set schema, entity-feature
  writes, linear scoring, feature confidence reads, surface routing, snapshot
  health evaluation, policy comparison, and active feature set v2.
- Added resilient client-side analytics event queuing.

## 2026-04-19

- Aligned architecture, API, proto, GraphQL, and Beads tracking with the
  event-first recommendation architecture and MVP contract scope.
- Added or completed major serving surfaces: Admin Service, source/artifact
  controllers, registry tables, compare, trending, discover, related
  technologies, trend series, explanations, frontend discovery UI, analytics
  mutation wiring, and backend hydration from catalog/trend/graph services.
- Implemented offline feature computation, recommendation candidate generation,
  heuristic ranking, streaming user-event ingestion, Redis freshness/session
  signals, graph and trend service PostgreSQL reads, and Meilisearch indexing.
- Added k3s manifests and non-local CI workflow support, plus many deployment
  fixes for KUBECONFIG, Postgres, PGDATA, restart behavior, and compose smoke.
- Split hosted vs manual validation workflows and restored bd instructions
  after cleanup.
- Added Admin API OpenAPI documentation, API audit findings, data layering
  model, and hyperscale-to-MVP mapping.
- Fixed Java/proto migration gaps, request context propagation, DateTime scalar
  handling, Java 21 build targets, Spotless formatting, frontend GraphQL URL
  resolution, and UI preview port conflicts.

## 2026-04-18

- Refactored and stabilized the pipeline with better parallelism, caching,
  correctness, Prefect orchestration, entity resolution, local Postgres loading,
  and psycopg2 support.
- Established core service and contract foundations: proto surfaces, registry
  schema, service skeletons, versioned GraphQL schema, feature registry,
  contract-backed gateway codegen, and a frontend shell.
- Added Docker Compose, helm, k3s, and self-hosted PVE CI/CD paths, including
  entity-catalog helm charting, rendered manifests, frontend preview/deploy
  support, and runner hardening.
- Repaired build and migration wiring, JDK 25 build regressions, protobuf
  plugin resolution, gateway CORS, and frontend host-port conflicts.
- Updated documentation for environment/workflow alignment and frontend Pages
  readiness.

## 2026-04-17

- Bootstrapped the TechPulse repository, architecture docs, API specs, imported
  project planning artifacts, and Beads issue tracking.
- Added initial architecture/API/operations documentation, deployment and
  sequence diagrams, VM provisioning runbook, and local developer setup script.
- Created the Gradle monorepo, version catalog, wrapper, and shared
  `techpulse-starter` auto-configuration module.
- Started the ETL pipeline with GitHub/HuggingFace ingestion, Stack Overflow,
  Wikidata, package registry, caching, and GitHub Actions integration.
- Hardened early CI and ingestion behavior around uv isolation, HuggingFace
  tokens, authenticated rate limits, workflow triggers, AVX/SIMD VM
  requirements, and Polars/Wikidata compatibility fixes.
