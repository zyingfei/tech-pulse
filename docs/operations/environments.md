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

## 2. Pull Request Validation
- **Target:** Standard GitHub Actions runners (`ubuntu-latest`).
- **Trigger:** On `pull_request` to the `main` branch.
- **Workflow:** `Pull Request Validation`.
- **Scope:**
    - Verifies JVM builds (`./gradlew assemble`).
    - Runs unit and component tests (`./gradlew test`).
- **Self-Contained:** Does not require access to private infrastructure or self-hosted runners.

## 3. Non-Local Integration Path
- **Target:** The self-hosted deployment environment (Integration).
- **Trigger:** On `push` to `main` or manual `workflow_dispatch`.
- **Workflow:** `Non-Local Integration`.
- **Scope:**
    - **Verify:** Full JVM build verification.
    - **Ingest:** Runs the batch ETL pipeline (Prefect + Parquet) using self-hosted worker resources.
    - **Deploy:** Applies K3s manifests or Helm charts directly to the cluster bound to the runner context.
- **Environment:** Defined via GitHub Environments and Secrets. No private IP addresses or hostnames are maintained in the repository source.
- **Remote test host support:** The same compose-based development and smoke commands can target a non-local Docker host by setting `TEST_ENV_HOST` and `TEST_ENV_USER` in a local `.env` file. `make seed-postgres` seeds the active Postgres target, and `make smoke` checks the active host instead of hard-coding `localhost`.
- **Browser E2E deployment:** The `Non-Local Integration` workflow builds the frontend image, loads it into k3s on the self-hosted runner, and exposes the shell on `http://<TEST_ENV_HOST>:4173`. The frontend container proxies same-origin `/graphql` to the Gateway on the runner host, so the repo never needs to carry private IPs or hostnames.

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
