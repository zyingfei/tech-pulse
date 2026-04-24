# QualityOps

One quality/evaluation/deployment spine for the browser companion and
browser-ranking stack.

**Source of truth:** [`docs/architecture/browser-qualityops-v1.md`](../docs/architecture/browser-qualityops-v1.md).

## One-minute tour

```
quality/
├── registry.yaml            # every suite lives here or it doesn't exist
├── schemas/                 # JSON Schema draft 2020-12
│   ├── quality-run.schema.json
│   ├── capture-fixture.schema.json
│   ├── linking-fixture.schema.json
│   └── ui-e2e-fixture.schema.json
├── fixtures/                # typed corpus
│   ├── browser-capture/     # 7 fixtures
│   ├── gateway-linking/     # 3 fixtures
│   └── ui-e2e/              # 3 fixtures
├── reports/                 # per-run artifacts (gitignored, sample/ checked in)
└── README.md                # this file

scripts/quality/
├── run.sh                   # tier-based dispatcher
├── replay.sh                # baseline-vs-candidate
├── report.sh                # markdown summary
├── validate_fixtures.sh     # JSON-schema check
├── alpha_deploy.sh          # change-type-routed alpha deploy
├── alpha_api_replay.sh      # snapshots → Workers proxy
├── alpha_compare.sh         # baseline vs candidate alpha diff
├── alpha_report.sh          # alpha markdown summary
└── index_gates.sh           # Meilisearch coverage gate
```

## Daily commands

```bash
# fastest local loop (tier 0: unit + schema)
make quality-fast
# or
bash scripts/quality/run.sh --tier 0

# offline baseline-vs-candidate (tier 0 + 1)
make quality-replay
# or
bash scripts/quality/replay.sh --baseline main --candidate HEAD

# one suite
bash scripts/quality/run.sh --suite bridge_filter_sweep

# regenerate golden snapshots for capture fixtures
cd techpulse-browser-companion && npm run quality:capture -- --suite golden

# PR-ready markdown summary from a run
bash scripts/quality/report.sh --run-id <runId>
```

## Alpha promotion

```bash
# 1. Change-type-routed alpha deploy (dry-run shows the plan)
QUALITY_ALPHA_DEPLOY_DRY_RUN=1 bash scripts/quality/alpha_deploy.sh \
    --auto --run-id <runId>

# 2. After deploy, replay captured snapshots at the Workers proxy
bash scripts/quality/alpha_api_replay.sh --run-id <runId>

# 3. Baseline vs candidate comparison
bash scripts/quality/alpha_compare.sh \
    --baseline https://techpulse-alpha-proxy.zyingfei.workers.dev \
    --candidate <candidate-url>

# 4. PR-ready alpha summary
bash scripts/quality/alpha_report.sh --run-id <runId>
```

## Adding a new suite

1. Pick its tier (0 contract · 1 offline replay · 2 hermetic package ·
   3 alpha API · 4 alpha browser e2e · 5 alpha canary/shadow).
2. Append an entry to `quality/registry.yaml`:
   ```yaml
   my_new_suite:
     owner: browser-companion  # or gateway, pipeline, qualityops
     tier: 1
     command: cd techpulse-browser-companion && npm run my-thing
     fixtureGlob: quality/fixtures/my-thing/**/*.json
     tags: [capture, ranking]
     artifacts:
       - my-new-suite.json
   ```
3. Make sure the command emits `quality-run/v1` JSON. If you inherit
   JUnit XML or stdout, the aggregator in `run.sh` converts it.
4. Add fixtures under `quality/fixtures/<kind>/` with a schema-valid
   header (`id`, `kind`, `url`, `labels`, `input`, `expect`).
5. Run `bash scripts/quality/run.sh --suite my_new_suite` and verify
   the report appears under `quality/reports/<runId>/`.

## Principles

See [`docs/architecture/browser-qualityops-v1.md`](../docs/architecture/browser-qualityops-v1.md)
for the full treatment. Short version:

- **P1** One registry (`quality/registry.yaml`).
- **P2** One report schema (`quality-run/v1`).
- **P3** Deterministic ranking stays baseline; ML enters as shadow
  behind `browser.ranking.shadow.enabled`.
- **P4** Tiered validation, narrowest route.
- **P5** Fixtures declare expectations; no hidden stopword lists in
  production code.

## Out of scope (follow-ups filed as bd)

- Consolidate `techpulse-browser-companion/fixtures/quality/` into the
  spine's `quality/fixtures/browser-capture/`.
- Extract alpha orchestration baked into
  `.github/workflows/non-local-integration.yml` into
  `scripts/quality/alpha_pipeline_smoke.sh`.
- Register `data_quality_v1_bdd` (pipeline Gherkin tests).
- Tighten cadence-ambiguity fixture (`maxForbiddenAnchors`) once
  gateway linker disambiguation improves.
