# TechPulse

A trend-aware technology recommendation engine that combines ten years of public ecosystem data with session-aware user behavior.

## What It Does

TechPulse helps engineers, architects, and technical leaders decide **what technologies to learn, adopt, compare, or watch** — backed by quantitative evidence from GitHub, Hacker News, Stack Overflow, package registries, and dependency graphs.

Instead of recommending movies, the system recommends:
- Technologies to learn next
- Technologies to evaluate for a project
- Adjacent tools in an ecosystem
- Rising alternatives to an incumbent stack
- Content collections (repos, papers, discussions, package ecosystems)

## Architecture Shape

TechPulse is intentionally small enough to run in a homelab, but it follows the shape of a large-scale recommendation platform. Source records and user behavior events are preserved first, then transformed into curated canonical datasets and low-latency serving projections. The recommendation API reads from serving stores, generates candidates from multiple providers, ranks them deterministically, and captures feedback for future session/profile-aware recommendations.

## Architecture

- **GraphQL federation** (DGS) for a unified discovery API
- **gRPC** for internal service contracts and low-latency fan-out
- **Spring Boot 3.4+** with a paved-road starter for common concerns
- **Virtual threads + structured concurrency** for parallel data fetching
- **Generational ZGC** on OpenJDK 21 for stable tail latency
- **Spring AI** with structured output for explainability
- **PostgreSQL + PGVector + Redis** for storage, semantic retrieval, and caching
- **Redpanda** for streaming signal processing
- **Python + Polars** for batch ETL and ML pipelines

## Project Structure

```
techpulse/
├── docs/                       # Design documents
│   ├── README.md               # Documentation guide
│   ├── architecture/
│   │   ├── prd.md              # Product Requirements
│   │   ├── system-architecture.md
│   │   ├── data-plane.md
│   │   └── control-plane.md    # Diagrams embedded in docs; standalone .mermaid files planned
│   ├── api/
│   │   ├── public-graphql.md   # GraphQL schema
│   │   ├── internal-grpc.md    # gRPC contracts
│   │   └── admin-control-api.md
│   └── operations/
│       └── bootstrap-plan.md   # Build/deployment plan
├── proto/                      # Shared .proto definitions
├── techpulse-starter/          # Shared Spring Boot starter
├── services/                   # Microservices
│   ├── gateway/                # GraphQL Gateway (DGS)
│   ├── entity-catalog/         # Entity Catalog Service
│   ├── trend-signal/           # Trend Signal Service
│   ├── recommendation/         # Recommendation Service
│   ├── graph-adjacency/        # Graph/Adjacency Service
│   ├── insight/                # Insight/Explanation Service (Spring AI)
│   └── streaming-signal/       # Streaming Signal Service
├── pipeline/                   # Python batch ETL
├── frontend/                   # Web UI (Vite + React + TypeScript)
├── deploy/                     # Docker Compose & K3s manifests
└── data/
    ├── raw/                    # downloaded source artifacts (gitignored)
    ├── curated/                # canonical datasets (gitignored)
    └── seeds/                  # manual entity seed lists (committed)
```

## 🛠️ Execution Pathways

TechPulse follows a three-path execution model to ensure consistency across local development, validation, and integration. For technical details, see the [Environment Documentation](docs/operations/environments.md).

### 1. Local Development (Workstation)
Uses Docker Compose for a fully self-contained experience.
```bash
# Setup workstation (JDK 21, Docker, Python, etc.)
./scripts/setup.sh

# Start backing services (Postgres, Redpanda, Redis)
make infra

# Build and generate the Parquet snapshots
make pipeline

# Seed local Postgres from the generated snapshots
make seed-postgres

# Start application services
make dev

# Start the local UI in a separate terminal
cd frontend
npm ci
npm run dev

# Back at the repo root, run smoke checks
cd ..

# Run integration/smoke checks
make smoke
```
Expected order: `make infra -> make pipeline -> make seed-postgres -> make dev -> make smoke`.

### 2. Hosted Validation (CI)
Automated validation for all contributors and merges.
- **Trigger:** Pull requests to `main` via [`.github/workflows/pr-validation.yml`](.github/workflows/pr-validation.yml) and pushes to `main` via [`.github/workflows/main-validation.yml`](.github/workflows/main-validation.yml).
- **Action:** Frontend install/codegen/build plus protobuf generation, Java assemble, and Java test on standard GitHub runners.

### 3. Non-Local Integration (Manual)
The production-aligned execution path on self-hosted resources.
- **Trigger:** Manual dispatch via [`.github/workflows/non-local-integration.yml`](.github/workflows/non-local-integration.yml).
- **Action:** Optional batch pipeline, Postgres seed, K3s deploy, shell smoke checks, and browser-facing query checks depending on the selected inputs.

For a remote Docker target, set `TEST_ENV_HOST` and `TEST_ENV_USER` in your local `.env` file. The `make` targets will use that host for `infra`, `dev`, `seed-postgres`, `ui-preview`, and `smoke`, while leaving the repository free of private hostnames.

The browser-facing test environment is driven by the manual `Non-Local Integration` workflow. When `deploy` is enabled it loads the frontend shell image into k3s on the self-hosted runner; when `deploy` is disabled, it can still bring up the compose-based preview shell for smoke and query checks. In both cases the UI is served on `http://<TEST_ENV_HOST>:4173` with same-origin `/graphql` proxying to the Gateway.

For a remote Docker target, set `TEST_ENV_HOST` and `TEST_ENV_USER` in your local `.env` file. The `make` targets will use that host for `infra`, `dev`, `seed-postgres`, and `smoke`, while leaving the repository free of private hostnames.

The browser-facing test environment is deployed by the `Non-Local Integration` GitHub Actions workflow. It builds the frontend shell image, loads it into k3s on the self-hosted runner, and serves the UI on `http://<TEST_ENV_HOST>:4173` with same-origin `/graphql` proxying to the Gateway.

If `HF_TOKEN` is not configured, the pipeline script skips the HuggingFace-backed sources and still processes the public HTTP-backed ingests.
Set `PIPELINE_SKIP_GH_ARCHIVE=1` and `PIPELINE_SKIP_HF=1` to force the fast CI-friendly pipeline path locally as well.

## Documentation

- [Changelog](CHANGELOG.md) — daily summaries from `main` through the current cutoff
- [Product Requirements](docs/architecture/prd.md)
- [Technical Specification](docs/architecture/system-architecture.md)
- [Contract-First Policy](docs/architecture/contract-first.md)
- [API Reference](docs/api/public-graphql.md) · [gRPC Contracts](docs/api/internal-grpc.md)
- [Bootstrap Plan](docs/operations/bootstrap-plan.md)

## Tech Stack

| Layer | Technology |
|-------|-----------|
| API Gateway | Spring Boot + DGS (GraphQL Federation) |
| Internal RPC | gRPC + Protobuf |
| Runtime | OpenJDK 21 (with Virtual Threads) |
| GC | Generational ZGC |
| LLM | Spring AI (OpenAI-compatible, pluggable) |
| Database | PostgreSQL 16 + PGVector |
| Cache | Redis 7 + Caffeine |
| Streaming | Redpanda + Spring Kafka |
| ETL | Python 3.11 + Polars + Prefect |
| ML | XGBoost + ONNX Runtime + sentence-transformers |
| Observability | Micrometer + Prometheus + Grafana |
| Frontend | Vite + React + TypeScript |

Java 25 remains a future experimental target. It is not required for the MVP runtime or CI workflow.

For the local UI shell, see [frontend/README.md](frontend/README.md).

## License

Apache License 2.0
