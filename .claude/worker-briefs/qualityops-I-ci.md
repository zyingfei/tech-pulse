# QualityOps I — CI integration

**Depends on:** B, D, E, F.
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. `.github/workflows/quality-gate.yml` — PR-triggered workflow that
   runs:
   - Tier 0 (contract): `gradle :services:gateway:test`,
     `gradle :services:admin-service:test`,
     `cd pipeline && uv run pytest`,
     `cd techpulse-browser-companion && npm test`,
     `scripts/quality/validate_fixtures.sh`
   - Tier 1 (offline replay): `scripts/quality/run.sh --tier 1`
   - Emits the `quality-run/v1` report as a workflow artifact.
   - Fails the PR if any Tier 0 suite fails OR if Tier 1
     `regressions[]` is non-empty.
2. PR comment hook that posts the
   `scripts/quality/report.sh` markdown summary on every push.
3. Enable for main, PRs into main. Skip on
   `docs/**` / `.claude/**`-only changes.
4. Keep the existing `non-local-integration.yml` for Tier 3/4
   alpha validation — this workflow is Tier 0/1 only, designed to
   run in <5 min on hosted runners.

## Acceptance

- A PR with intentional regression (e.g. remove Kubernetes from
  curated seed) fails the quality-gate workflow with a clear
  reason in the PR comment.
- Clean PRs get a green quality-gate and a comment reading
  something like "11/11 suites passed, 0 regressions, report:
  <artifact link>".
- Workflow runs in <5 min p50 on hosted runners (measured).

## Non-goals

- Do not move Tier 3–5 (alpha) into CI — those are cost-gated and
  run manually via `gh workflow run non-local-integration.yml` or
  `scripts/quality/alpha_deploy.sh`.
- Do not replace the existing gateway-only CI workflow; add
  alongside it.
