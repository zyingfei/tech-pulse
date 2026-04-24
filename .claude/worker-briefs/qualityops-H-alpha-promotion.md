# QualityOps H — Alpha promotion workflow

**Depends on:** B, D, E.
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. `scripts/quality/alpha_deploy.sh --auto --run-id <id>` —
   change-type router. Detects changed files via
   `git diff --name-only origin/main...HEAD`, picks the narrowest
   route per §"Change-type routing" in the architecture doc:
   - `techpulse-browser-companion/**` only → build extension, skip
     backend deploy, run browser e2e
   - `services/gateway/**` only → build + deploy candidate gateway
     image only, run gateway replay + minimal e2e
   - `data/seeds/**` or `pipeline/src/load_postgres.py` → run
     catalog gates, rebuild affected index, run snapshots + e2e
   - `pipeline/src/**` → scoped pipeline stages only
     (`pipeline_stages=ingest,resolve,load,index` by default)
   Records image digests + config versions to
   `quality/reports/<runId>/alpha-deploy.json`.
2. `scripts/quality/alpha_api_replay.sh` — POSTs captured snapshots
   from `quality/fixtures/browser-capture/**` at the alpha gateway
   (or the Workers proxy) and emits a `quality-run/v1` suite.
3. `scripts/quality/alpha_compare.sh --baseline <url>
   --candidate <url>` — baseline-vs-candidate. Hits both, diffs
   the response per fixture, emits `alpha-compare.json`.
4. `scripts/quality/alpha_report.sh` — markdown summary suitable
   for PR bodies (table of fixtures × baseline/candidate, latency
   p95 delta, regression callouts, promote/reject verdict).
5. Register all four under Tier 3–5 in `quality/registry.yaml`.

## Acceptance

- `alpha_deploy.sh --auto` on a companion-only change skips the
  `deploy=true` workflow entirely and runs only the extension e2e.
- `alpha_deploy.sh --auto` on a gateway-only change triggers
  `non-local-integration.yml` with `run_pipeline=false` and
  (when implemented) a candidate-only deploy overlay.
- `alpha_api_replay.sh` works against the Workers proxy URL (from
  `techpulse-alpha-proxy.zyingfei.workers.dev`) — not the LAN
  NodePort. Reuses the companion's `.env.alpha` hostname.
- The report includes trace IDs so operators can jump to Grafana
  Explore for any failing fixture.

## Non-goals

- No changes to the existing `non-local-integration.yml` workflow.
  `alpha_deploy.sh` dispatches it with different inputs; workflow
  internals stay intact.
- No Cloudflare Access JWT handling — unauthenticated alpha is
  still the current reality.
- Candidate-only deployment overlay is out-of-scope for v1 if K3s
  doesn't already support blue-green; ship the single-deployment
  shape first and flag the follow-up.
