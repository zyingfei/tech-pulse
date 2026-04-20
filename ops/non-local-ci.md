# Alpha (Non-Local) CI Operations

The Non-Local Integration workflow (`non-local-integration.yml`) runs full-stack integration tests on a self-hosted runner with K3s. This environment is also referred to as **alpha**. See [docs/operations/environments.md](../docs/operations/environments.md) for the architecture overview.

## Triggering the Workflow

**GitHub UI:** Actions → Non-Local Integration → Run workflow → fill inputs → Run.

The workflow is `workflow_dispatch` only — it never runs automatically.

### Inputs

| Input | Type | Default | Description |
|-------|------|---------|-------------|
| `deploy` | boolean | `true` | Build Docker images and apply K3s manifests |
| `run_pipeline` | boolean | `false` | Trigger the batch Prefect pipeline Job in K3s |
| `corpus_profile` | choice | `homelab_full` | Dataset size: `smoke`, `homelab_small`, `homelab_full` |
| `run_smoke` | boolean | `true` | Health-check frontend and gateway after deploy |
| `run_e2e` | boolean | `false` | GraphQL query validation (requires pipeline data) |
| `pipeline_force` | boolean | `false` | Bypass parquet cache; force re-ingest from all sources |

---

## Common Run Modes

### Deploy-only

```
deploy=true  run_pipeline=false  run_smoke=true  run_e2e=false
```

Builds and loads the frontend, Java services, and pipeline Docker images into K3s, applies manifests, restarts all deployments, then verifies that frontend and gateway respond. Use this to confirm a code change deploys cleanly without waiting for a full pipeline run.

### Full pipeline run

```
deploy=true  run_pipeline=true  corpus_profile=homelab_full  run_smoke=true  run_e2e=true
```

The complete integration test: deploy → seed the entity catalog → smoke-check services → validate a GraphQL search returns real data. Use this before merging changes that touch the pipeline, data model, or GraphQL layer.

### Pipeline with force re-ingest

```
deploy=true  run_pipeline=true  pipeline_force=true  corpus_profile=homelab_full
```

Forces all ingest stages to re-run even if their output Parquet exists and is current. Use this when upstream sources changed (new HuggingFace dataset version, Wikidata dump refresh) or when the cached data is suspect. Timeout increases from 30 min to 90 min to accommodate HuggingFace dataset downloads.

### E2E after a previous pipeline run

```
deploy=false  run_pipeline=false  run_smoke=true  run_e2e=true
```

Skips deploy and pipeline; just re-runs smoke and GraphQL checks against whatever is already running. Useful for debugging a failing assertion without waiting for a full redeploy.

---

## Expected Runtimes

| Mode | corpus_profile | pipeline_force | Approx. Duration |
|------|---------------|----------------|-----------------|
| Deploy-only | — | — | 5–10 min |
| Deploy + smoke | — | — | 6–12 min |
| Deploy + pipeline | `smoke` | false | 20–30 min |
| Deploy + pipeline | `homelab_small` | false | 35–50 min |
| Deploy + pipeline | `homelab_full` | false | 60–90 min |
| Deploy + pipeline | `homelab_full` | true | 90–120 min |

**Caching:** Docker images are cached in a local registry (`localhost:5000`) by content hash. Pipeline Parquet outputs are cached under `~/.cache/techpulse/` for 24 hours. Subsequent runs within that window are significantly faster.

---

## Required Runner Setup

The workflow requires a self-hosted GitHub Actions runner registered to the repository.

**System dependencies:**
- K3s installed with kubeconfig at `/etc/rancher/k3s/k3s.yaml`
- Docker Engine with BuildKit support
- `kubectl` (bundled with K3s or installed separately)
- `curl`, `python3` (used by monitoring and smoke scripts)
- Java 21 (Temurin; the workflow installs it via `actions/setup-java`)

**Persistent caches** (must survive between runs for meaningful speedup):

| Path | Contents |
|------|----------|
| `~/.cache/techpulse/` | Pipeline Parquet artifacts (24 h reuse window) |
| `~/.cache/uv/` | Python / Prefect environment cache |
| `~/.cache/huggingface/` | HuggingFace datasets (only populated with `HF_TOKEN`) |
| `localhost:5000/` | Local Docker image registry (content-hash cached layers) |

**Registering the runner:**

```bash
./config.sh --url https://github.com/zyingfei/tech-pulse \
            --token <RUNNER_TOKEN> \
            --labels self-hosted
./run.sh
```

---

## Required Secrets and Variables

### `HF_TOKEN` (GitHub Secret)

HuggingFace API token. **Optional** — if absent the pipeline skips HF-backed dataset sources and processes only public HTTP sources. Set it to enable full corpus coverage.

Set at: Repository → Settings → Secrets and variables → Actions → Secrets → `HF_TOKEN`

The workflow injects it into K3s as a `pipeline-secrets` Secret on every deploy:

```bash
kubectl -n techpulse create secret generic pipeline-secrets \
  --from-literal=hf-token="<HF_TOKEN>"
```

### `TEST_ENV_HOST` (GitHub Environment variable)

Hostname or IP of the K3s node. Defaults to `localhost` when unset. Set this when the runner is not the same machine as the K3s node (e.g., a separate homelab server).

Set at: Repository → Settings → Environments → Default → Variables → `TEST_ENV_HOST`

**Service ports used by the workflow:**

| Service | NodePort |
|---------|----------|
| Frontend | `30173` |
| Gateway | `30080` |
| Admin service | `30087` |

---

## Reading Failure Logs

### Docker build failures

Build scripts print `[servicename]` prefixes. Look for lines like:

```
[entity-catalog] building -> techpulse/entity-catalog:test-env
[error] 1 build script(s) failed
```

To debug locally: `./scripts/build_and_load_java_k3s_images.sh` (or the frontend/pipeline equivalent). Check Gradle output for compilation errors.

### K3s rollout failures

```
[wait] deployment/entity-catalog
error: deployment/entity-catalog: rollout status check failed: ...
```

Inspect the pod:

```bash
kubectl -n techpulse get pods
kubectl -n techpulse describe pod <pod-name>
kubectl -n techpulse logs <pod-name>
```

Common causes: image pull failure (check local registry), startup probe timeout (check resource limits), or bad config/secret injection.

### Pipeline trigger failures

```
[pipeline] ERROR: admin-service did not respond after 60s
```

The admin-service retries for 60 s after rollout. If it still fails:

```bash
kubectl -n techpulse get pods -l app=admin-service
kubectl -n techpulse logs deployment/admin-service
```

Check that port `30087` is reachable from `TEST_ENV_HOST`.

### Pipeline execution failures

The monitor step streams filtered log lines. On failure it prints the last 100 lines from the K3s Job:

```
❌ Pipeline FAILED
[pipeline] ERROR: ... HF_TOKEN not configured — skipping HuggingFace ingest
```

Retrieve full logs manually:

```bash
kubectl -n techpulse logs job/<JOB_NAME>
# or via the admin CLI:
./scripts/tp-pipeline.sh logs
```

Check that `pipeline-secrets` exists:

```bash
kubectl -n techpulse get secret pipeline-secrets
```

### Smoke check failures

```
[smoke] not ready yet (attempt 24/24, frontend=false gateway=true) — retrying in 5s
```

The smoke step retries for up to 120 s. If it exhausts retries:

```bash
kubectl -n techpulse get svc           # verify NodePorts are exposed
kubectl -n techpulse get pods          # check readiness
kubectl -n techpulse logs deployment/frontend
```

### E2E assertion failures

```
AssertionError: Kubernetes not found in results: {'totalCount': 0, 'items': []}
```

The entity catalog is empty or the search index wasn't populated. Verify the pipeline ran and loaded Postgres:

```bash
kubectl -n techpulse logs job/<JOB_NAME> | grep "Load Postgres"
```

If the pipeline ran without `HF_TOKEN`, GitHub Archive and HuggingFace sources were skipped, which may leave the catalog too sparse for the Kubernetes assertion to pass. Re-run with `HF_TOKEN` set.
