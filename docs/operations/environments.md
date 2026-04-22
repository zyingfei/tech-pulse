# Execution Environments

This document outlines the three primary paths for executing the TechPulse codebase.

## 1. Local Development Environment
- **Target:** Developer workstation (macOS/Linux).
- **Core Technology:** Docker Compose.
- **Goal:** Rapid iteration, local testing, and offline development.
- **Backing Services:** Fully self-contained infra stack (Postgres, Redis, Redpanda) running locally.
- **Critical Command:**
  ```bash
  make infra  # Start local backing services
  make pipeline
  make seed-postgres
  make dev    # Start all services (infra + app)
  make smoke  # Run local integration/smoke checks
  ```
- **macOS walkthrough (incl. HTTP-proxy setups):** [`mac-compose-deploy.md`](mac-compose-deploy.md)

## 2. Hosted Validation
- **Target:** Standard GitHub Actions runners (`ubuntu-latest`).
- **Trigger:** Pull requests to `main` via [`pr-validation.yml`](../../.github/workflows/pr-validation.yml) and pushes to `main` via [`main-validation.yml`](../../.github/workflows/main-validation.yml).
- **Scope:**
    - Frontend install, GraphQL codegen, and production build.
    - Protobuf generation, Java assemble, and Java test execution.
- **Self-Contained:** Does not require access to private infrastructure or self-hosted runners.

## 3. Non-Local Integration Path
- **Target:** The self-hosted integration runner.
- **Trigger:** Manual `workflow_dispatch` via [`non-local-integration.yml`](../../.github/workflows/non-local-integration.yml) by default. Optional schedule, release, or label triggers can be added later if they remain cheap and predictable.
- **Workflow Inputs:**
    - `corpus_profile`: `smoke`, `homelab_small`, or `homelab_full`.
    - `run_pipeline`: run the batch Prefect pipeline.
    - `seed_postgres`: seed the active Postgres target.
    - `deploy`: deploy the k3s frontend shell.
    - `run_smoke`: run remote smoke checks against the shell and gateway.
    - `run_e2e`: run browser-facing query checks through the shell proxy.
- **Scope:**
    - `run_pipeline` executes `TECHPULSE_CORPUS_PROFILE=<profile> make pipeline`.
    - `seed_postgres` runs `make seed-postgres` against the active target.
    - `deploy` builds and loads the frontend image, applies the k3s manifests, and restarts the frontend rollout.
    - When `deploy` is disabled, the workflow can use `make ui-preview` to stand up the compose-based browser shell without touching k3s.
    - `run_smoke` and `run_e2e` validate the shell on port `4173` and the gateway on port `8080`.
- **Environment:** Defined via GitHub Environments and Secrets. No private IP addresses or hostnames are maintained in the repository source.
- **Remote test host support:** The same compose-based development and preview commands can target a non-local Docker host by setting `TEST_ENV_HOST` and `TEST_ENV_USER` in a local `.env` file. `make seed-postgres` seeds the active Postgres target, and `make smoke` checks the active host instead of hard-coding `localhost`.

---

### Artifact Layout

`make pipeline` produces raw and curated artifacts using the selected corpus profile:

```bash
TECHPULSE_CORPUS_PROFILE=smoke make pipeline          # minimal fast path (default for local dev)
TECHPULSE_CORPUS_PROFILE=homelab_small make pipeline  # modest dataset for homelab
TECHPULSE_CORPUS_PROFILE=homelab_full make pipeline   # full dataset for homelab
```

Artifacts are written to (see [system-architecture.md §4.1](../architecture/system-architecture.md) for named file list):

```
data/raw/<source>/...       # preserved source records (gitignored)
data/curated/               # curated datasets (gitignored)
data/serving/               # pre-built serving projections if used on disk (gitignored)
data/seeds/                 # committed seed lists
```

### Environment Independence
1. **No Cross-Pollination:** The Local Development environment is entirely independent of the Non-Local Integration environment. Local services should never depend on remote services.
2. **Secrets Management:** Non-local integration credentials (e.g., `HF_TOKEN`) are managed via GitHub Repository Secrets.
3. **Database Seeds:** The local environment uses `make pipeline` followed by `make seed-postgres` to seed a local Postgres instance from curated Parquet files. The non-local integration environment maintains its own persistent storage and deployment strategy.
4. **Corpus profiles:** Use `TECHPULSE_CORPUS_PROFILE=smoke` for fast local iteration. The pipeline skips large source downloads for the smoke profile while still exercising the raw/curated/serving artifact layout.

### Branch Protection
1. Require hosted validation checks only: `PR Validation` for pull requests and `Main Validation` for pushes to `main`.
2. Do not require `Non-Local Integration` for ordinary merges.
3. Treat deployment, smoke, and E2E checks as opt-in quality gates for manual or release-time verification.
