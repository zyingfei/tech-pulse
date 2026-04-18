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

## Architecture

- **GraphQL federation** (DGS) for a unified discovery API
- **gRPC** for internal service contracts and low-latency fan-out
- **Spring Boot 3.4+** with a paved-road starter for common concerns
- **Virtual threads + structured concurrency** for parallel data fetching
- **Generational ZGC** (OpenJDK 25) for stable tail latency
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
│   │   ├── control-plane.md
│   │   └── deployment.mermaid  # Infrastructure diagrams
│   │   └── seq-discoverTechnologies.mermaid
│   │   └── seq-stream-freshness.mermaid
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
├── frontend/                   # Web UI
├── deploy/                     # Docker Compose & K3s manifests
└── data/                       # Data seeds & snapshots
```

## Quick Start

### 1. Environment Setup

To begin developing, run the idempotent setup script to automatically provision OpenJDK 25, OrbStack, Node.js, Python 3.11, and `uv`:

```bash
# Verify and install dependencies
./scripts/setup.sh
```

### 2. Local Usage

Once configured, use the unified `Makefile` logic to bootstrap and interact with the cluster securely:

```bash
# Start infrastructure (Postgres, Redis, Meilisearch, Redpanda)
make infra

# Start all services
make dev

# Run batch pipeline
make pipeline

# Open UI
open http://localhost:5173
```

### 3. Self-Hosted CI/CD

Pushes to `main` trigger [`.github/workflows/pve_cicd.yml`](.github/workflows/pve_cicd.yml) on the self-hosted PVE runner. The workflow:

- builds the JVM modules with `make build` (`./gradlew assemble`)
- runs the batch ETL smoke pipeline with `make pipeline` in CI through a Prefect flow, reusing persistent caches under `~/.cache/techpulse`, `~/.cache/uv`, and HuggingFace cache directories
- applies the K3s bootstrap manifests with `make deploy` when a kubeconfig is present, or renders them with `kubectl kustomize` in CI when the runner does not have cluster access

If `HF_TOKEN` is not configured, the pipeline script skips the HuggingFace-backed sources and still processes the public HTTP-backed ingests.
Set `PIPELINE_SKIP_GH_ARCHIVE=1` and `PIPELINE_SKIP_HF=1` to force the fast CI-friendly pipeline path locally as well.

## Documentation

- [Product Requirements](docs/architecture/prd.md)
- [Technical Specification](docs/architecture/system-architecture.md)
- [API Reference](docs/api/public-graphql.md) · [gRPC Contracts](docs/api/internal-grpc.md)
- [Bootstrap Plan](docs/operations/bootstrap-plan.md)

## Tech Stack

| Layer | Technology |
|-------|-----------|
| API Gateway | Spring Boot + DGS (GraphQL Federation) |
| Internal RPC | gRPC + Protobuf |
| Runtime | OpenJDK 25 (with Virtual Threads) |
| GC | Generational ZGC |
| LLM | Spring AI (OpenAI-compatible, pluggable) |
| Database | PostgreSQL 16 + PGVector |
| Cache | Redis 7 + Caffeine |
| Streaming | Redpanda + Spring Kafka |
| ETL | Python 3.11 + Polars + Prefect |
| ML | XGBoost + ONNX Runtime + sentence-transformers |
| Observability | Micrometer + Prometheus + Grafana |
| Frontend | Vite + Cloudflare Pages |

## License

Apache License 2.0
