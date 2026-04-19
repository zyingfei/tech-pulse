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
- **Browser E2E preview:** Run `make pipeline` and `make seed-postgres` first if you need fresh catalog data, then run `make ui-preview` to build and serve the frontend shell on `http://<TEST_ENV_HOST>:4173`. The preview target derives `UI_PREVIEW_GRAPHQL_ENDPOINT` and `UI_PREVIEW_ALLOWED_ORIGIN_PATTERNS` from `TEST_ENV_HOST` unless you override them in `.env`, so the browser can talk to the live Gateway without private hostnames in the repo.

---

### Environment Independence
1. **No Cross-Pollination:** The Local Development environment is entirely independent of the Non-Local Integration environment. Local services should never depend on remote services.
2. **Secrets Management:** Non-local integration credentials (e.g., `HF_TOKEN`) are managed via GitHub Repository Secrets.
3. **Database Seeds:** The local environment uses `make pipeline` followed by `make seed-postgres` to seed a local Postgres instance from Parquet files. The non-local integration environment maintains its own persistent storage and deployment strategy.
