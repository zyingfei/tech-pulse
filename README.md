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
- **Spring Boot** with a paved-road starter for common concerns
- **Virtual threads + structured concurrency** for parallel data fetching
- **Generational ZGC** for stable tail latency
- **Spring AI** with structured output for explainability
- **PostgreSQL + PGVector + Redis** for storage, semantic retrieval, and caching
- **Redpanda** for streaming signal processing
- **Python + Polars** for batch ETL and ML pipelines

## Project Structure

```
techpulse/
├── docs/                       # Design documents
│   ├── prd.md                  # Product Requirements
│   ├── technical-spec.md       # Architecture & API Spec
│   └── mvp-bootstrap-plan.md   # Build Plan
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

```bash
# Start infrastructure
make infra

# Start all services
make dev

# Run batch pipeline
make pipeline

# Open UI
open http://localhost:5173
```

## Documentation

- [Product Requirements](docs/prd.md)
- [Technical Specification](docs/technical-spec.md)
- [MVP Bootstrap Plan](docs/mvp-bootstrap-plan.md)

## Tech Stack

| Layer | Technology |
|-------|-----------|
| API Gateway | Spring Boot + DGS (GraphQL Federation) |
| Internal RPC | gRPC + Protobuf |
| Runtime | Java 21+ with Virtual Threads |
| GC | Generational ZGC |
| LLM | Spring AI (OpenAI-compatible, pluggable) |
| Database | PostgreSQL 16 + PGVector |
| Cache | Redis 7 |
| Streaming | Redpanda |
| ETL | Python + Polars + DuckDB |
| ML | XGBoost/LightGBM + sentence-transformers |
| Observability | Micrometer + Prometheus + Grafana |
| Frontend | Vite + Cloudflare Pages |

## License

Apache License 2.0
