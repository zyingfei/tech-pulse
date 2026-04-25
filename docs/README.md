# TechPulse Documentation

This directory contains the design, API, and operations documentation for the TechPulse project.

## Structure

```
docs/
├── README.md              # This file
├── testing.md             # Four-tier testing methodology + eval loop + QualityOps pointer
├── architecture/          # System design and architecture
│   ├── prd.md             # Product Requirements Document
│   ├── system-architecture.md  # Overall system architecture and service specs
│   ├── contract-first.md  # Contract-first development rules
│   ├── data-plane.md      # Data-plane services and responsibilities
│   ├── control-plane.md   # Control-plane services and governance
│   ├── browser-qualityops-v1.md  # QualityOps spine — registry, schema, CLI, alpha promotion
│   ├── browser-companion-shadow.md  # Browser companion active/shadow integration
│   ├── adr-0004-generic-categorizer.md  # Generic entity categorizer ADR
│   └── adrs/              # Additional ADRs (alpha Cloudflare Access, etc.)
│
├── api/                   # API contracts
│   ├── public-graphql.md  # Public GraphQL schema (DGS Federation)
│   ├── internal-grpc.md   # Internal gRPC service contracts
│   └── admin-control-api.md  # Admin REST API for control plane
│
├── operations/            # Operational guides and planning
│   ├── bootstrap-plan.md      # MVP build plan with milestones
│   ├── environments.md        # Local / hosted / non-local execution pathways
│   ├── mac-compose-deploy.md  # macOS local Docker-Compose deploy
│   └── shared-cache.md        # TECHPULSE_CACHE_ROOT discipline
│
├── security/              # Perimeter + auth
│   ├── alpha-access.md    # Alpha access + Cloudflare Access overview
│   └── extension-cors.md  # Browser extension CORS contract
│
└── eval/                  # Disciplined offline eval loop
    └── README.md          # Eval protocol (held-out test invariant, etc.)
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
| [`browser-qualityops-v1.md`](architecture/browser-qualityops-v1.md) | QualityOps spine — one registry, one report schema, tiered validation, alpha promotion | Browser-stack owners |
| [`browser-companion-shadow.md`](architecture/browser-companion-shadow.md) | Browser companion active/shadow integration | Browser-stack owners |
| [`testing.md`](testing.md) | Four-tier testing (unit → Mac compose → Mac pipeline → alpha) + eval loop | All engineers |
| [`public-graphql.md`](api/public-graphql.md) | GraphQL schema reference | Frontend, gateway |
| [`internal-grpc.md`](api/internal-grpc.md) | gRPC contracts | Service developers |
| [`admin-control-api.md`](api/admin-control-api.md) | Admin/ops REST API | Operators |
| [`security/alpha-access.md`](security/alpha-access.md) | Cloudflare Access perimeter + alpha SSH/kubectl | Operators, on-call |
| [`security/extension-cors.md`](security/extension-cors.md) | Extension CORS contract | Companion + gateway |
| [`operations/bootstrap-plan.md`](operations/bootstrap-plan.md) | Implementation milestones | Builders |
| [`operations/environments.md`](operations/environments.md) | Local / hosted / non-local execution pathways | All engineers |
| [`operations/mac-compose-deploy.md`](operations/mac-compose-deploy.md) | Step-by-step macOS local deploy (Docker Compose), including HTTP-proxy setups | Local dev, on-call |
| [`operations/shared-cache.md`](operations/shared-cache.md) | TECHPULSE_CACHE_ROOT discipline — one download per source across all contexts | Pipeline owners |
| [`eval/README.md`](eval/README.md) | Disciplined offline eval loop — locked test set, iteration on train+val only | Ranking owners |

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
