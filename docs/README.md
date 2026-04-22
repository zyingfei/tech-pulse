# TechPulse Documentation

This directory contains the design, API, and operations documentation for the TechPulse project.

## Structure

```
docs/
├── README.md              # This file
├── architecture/          # System design and architecture
│   ├── prd.md             # Product Requirements Document
│   ├── system-architecture.md  # Overall system architecture and service specs
│   ├── contract-first.md  # Contract-first development rules
│   ├── data-plane.md      # Data-plane services and responsibilities
│   ├── control-plane.md   # Control-plane services and governance
│   └── *.mermaid          # Architecture diagrams (rendered via Mermaid)
│
├── api/                   # API contracts
│   ├── public-graphql.md  # Public GraphQL schema (DGS Federation)
│   ├── internal-grpc.md   # Internal gRPC service contracts
│   └── admin-control-api.md  # Admin REST API for control plane
│
├── operations/            # Operational guides and planning
│   └── bootstrap-plan.md  # MVP build plan with milestones
│
└── (legacy)               # Old flat structure files have been moved
```

## Guiding Principles

- **Separation of concerns**: The architecture is split into a **data plane** (user-facing, low-latency serving) and a **control plane** (governance, batch, model training, configuration). See `architecture/data-plane.md` and `architecture/control-plane.md`.
- **Paved road**: All services use the shared `techpulse-starter` module for common concerns (security, tracing, metrics, resilience).
- **Event/lake-first foundation**: Raw source records and user behavior events are preserved before canonical and serving projections are derived.
- **Projection-based serving**: User-facing APIs read from Postgres, pgvector, search, Redis, and cache projections — not directly from raw artifacts.
- **Deterministic hot path**: Candidate generation and ranking do not require LLM calls.
- **Batch + stream + feedback**: Batch builds durable catalog/features; streaming and nearline paths update freshness, user behavior, session profile, and feedback-derived features.
- **Contract-first**: GraphQL, proto, OpenAPI, and Flyway sources of truth must be updated before generated docs or clients.

## Key Documents

| Document | Purpose | Audience |
|----------|---------|----------|
| [`prd.md`](architecture/prd.md) | What we're building and why | Product, stakeholders |
| [`system-architecture.md`](architecture/system-architecture.md) | Complete technical architecture | Engineers, architects |
| [`contract-first.md`](architecture/contract-first.md) | Source-of-truth rules for GraphQL, proto, OpenAPI, and Flyway | Engineers, agents |
| [`data-plane.md`](architecture/data-plane.md) | Data-plane service design | Service owners |
| [`control-plane.md`](architecture/control-plane.md) | Control-plane governance | Platform team |
| [`public-graphql.md`](api/public-graphql.md) | GraphQL schema reference | Frontend, gateway |
| [`internal-grpc.md`](api/internal-grpc.md) | gRPC contracts | Service developers |
| [`admin-control-api.md`](api/admin-control-api.md) | Admin/ops REST API | Operators |
| [`bootstrap-plan.md`](operations/bootstrap-plan.md) | Implementation milestones | Builders |
| [`mac-compose-deploy.md`](operations/mac-compose-deploy.md) | Step-by-step macOS local deploy (Docker Compose), including HTTP-proxy setups | Local dev, on-call |

## Diagrams

Mermaid diagrams are embedded directly in the architecture docs and render automatically on GitHub or in any Mermaid-compatible Markdown viewer:

- [High-level component diagram](architecture/system-architecture.md#21-high-level-component-diagram) — Service topology and data layer
- [Discovery request flow](architecture/system-architecture.md#22-request-flow--discovery-query) — End-to-end GraphQL discovery sequence
- [Batch pipeline architecture](architecture/system-architecture.md#41-batch-pipeline) — Raw → curated → serving projection flow
- [Recommendation pipeline](architecture/system-architecture.md#35-recommendation-service) — Multi-stage candidate generation and ranking

Standalone `.mermaid` files (`deployment.mermaid`, `seq-discoverTechnologies.mermaid`, `seq-stream-freshness.mermaid`) are planned for a future infrastructure pass.

To view diagrams locally, use a Mermaid-compatible viewer (e.g., [Mermaid CLI](https://github.com/mermaid-js/mermaid-cli) or VS Code extension).

## Contributing

When adding or updating documentation:

1. Place new architecture diagrams in `docs/architecture/`.
2. Define new API contracts in `docs/api/` (use Protocol Buffers for gRPC, SDL for GraphQL).
3. Keep `docs/architecture/contract-first.md` in sync when schema or IDL sources change.
4. Update this README if you add a new top-level section.
5. Ensure all links are relative and avoid absolute paths.
6. Keep diagrams in sync with the code — a diagram drift is worse than no diagram.

## Related

- See [`architecture/system-architecture.md`](architecture/system-architecture.md) for the full technical specification.
- See [`operations/bootstrap-plan.md`](operations/bootstrap-plan.md) for the implementation roadmap.
