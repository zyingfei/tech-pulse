# Testing methodology

This repo has four kinds of tests and one disciplined eval loop. Always
walk the tiers from cheap to expensive — never jump straight to alpha
for a change a unit test would have caught.

> **For browser companion + browser-ranking changes**, the canonical
> workflow is **Browser QualityOps v1** — see
> [docs/architecture/browser-qualityops-v1.md](architecture/browser-qualityops-v1.md).
> That document defines one quality registry
> (`quality/registry.yaml`), one report schema (`quality-run/v1`),
> and one CLI surface (`npm run quality:*`) spanning capture →
> linking → ranking → UI → alpha. Once the spine is implemented on
> branch `feat/browser-qualityops-spine`, every browser change flows
> through that workflow. The tiers below remain authoritative for
> non-browser work (pipeline, infrastructure, data).

## Test tiers (cheap → expensive)

### Tier 1 — unit tests (workstation, ~10s)

- **Pipeline (Python)**: `cd pipeline && uv run pytest tests/ --ignore=tests/smoke_pipeline.py --ignore=tests/bdd -q`
- **Services (Java)**: `./gradlew test` (or `./gradlew :services:<name>:test` for one).
- **Frontend**: `cd frontend && npm run build` (type-check + codegen + vite build; there's no functional test runner yet).
- **Catches**: logic bugs, SQL param wiring, schema/resolver mismatches, regressions.
- **Rule**: never push with Tier 1 red. CI only runs Java + frontend — pipeline pytest is local-only, so running it IS the gate.

### Tier 2 — Mac compose smoke (~5 min)

- Two offline Macs on the LAN (see `memory/local_validation_macs.md`). Use when Tier 1 passed and you changed a service or GraphQL surface.
- `docker compose up -d --build <service>` → curl the affected GraphQL/HTTP path.
- **Catches**: startup-config bugs (env vars, JDBC wiring), Flyway migrations, gateway↔service interop.
- **Missed on purpose**: HF dataset download, realistic training, full BDD @live.

### Tier 2b — Mac pipeline (~5–15 min with cached parquets)

- Transfer raw parquets from alpha: `rsync alpha:/var/cache/techpulse/parquet/homelab_full/` → Mac `~/.cache/techpulse/parquet/homelab_full/` (~140 MB, skips the 7.6 GB HF cache).
- Run `PIPELINE_STAGES="resolve,load,enrich,features,index,train" TECHPULSE_CORPUS_PROFILE=homelab_full PIPELINE_TRAIN=1 <pipeline entrypoint>`.
- Gotchas:
  - `_parquet_is_current` only restores cache → workspace for active stages. If you skip `ingest`, either include it (it's a no-op when cache is fresh) or manually `cp $CACHE_ROOT/parquet/<profile>/*.parquet ./data/`.
  - `entity_aliases.parquet` comes from `resolve`. Skipping it hard-fails `load_postgres`.
  - Slice-flush read path needs `discussion_signals.parquet/part-NNNN.parquet` partitioning.
  - Override `LABEL_FRESHNESS_GATE_DAYS=36500` to exercise engagement-label mixing on stale 2023 data.

### Tier 3 — alpha K3s full (~20–60 min)

- `gh workflow run non-local-integration.yml --ref <branch> -f deploy=true -f run_pipeline=true -f corpus_profile=homelab_full -f run_training=true`.
- Use for **final** pre-merge validation, not iteration. Alpha parquet cache persists across deploys — subsequent runs with `pipeline_force=false` complete in ~3 min.
- Always pair with `Monitor` (logs) + `Monitor` (workflow state). Never sleep-poll; silence is not success.

## Test categories by scope

- **Unit** — `pipeline/tests/test_*.py` and `services/*/src/test/java/**`. No DB, no network.
- **Integration** — `services/*/src/test/java/**IntegrationTest.java` (JdbcCatalogRepositoryIntegrationTest uses testcontainers-style setup).
- **BDD `@live`** — `pipeline/tests/bdd/features/*.feature` with `@live` tag runs against alpha's GraphQL/DB. Needs `BDD_{GATEWAY,GRAPHQL,DB,FRONTEND,ADMIN,PROMETHEUS}_URL` env vars; all six must be set or the suite skips.
- **Smoke pipeline** — `pipeline/tests/smoke_pipeline.py` does an end-to-end dry-run; keep it green after any ingest/feature code change.

## Disciplined offline eval loop

Distinct from code tests — this is how we measure ranking quality without cheating. Protocol lives in `docs/eval/README.md`; key invariants:

1. **LLM-generated benchmark** — `data/eval/queries.csv` (80 queries, 4 slices) + `data/eval/ground_truth.csv` (graded relevance 1–5).
2. **Stratified train/val/test split** (48/16/16) with deterministic seed. Test set fingerprint locked in `docs/eval/TEST_FINGERPRINT.txt`.
3. **Each PR creates an eval round artifact** at `data/eval/<YYYYMMDD-HHMM>/`.
4. **Iterate on train+val** only. Use `compute_eval_metrics.py --hide-test` during iteration.
5. **Inspect raw failures** via `pipeline/src/inspect_eval_failures.py`. Read the worst queries; the pattern tells you the fix.
6. **Shadow graduates** only when `pipeline/src/eval_graduation_gate.py` passes on val (shadow ≥ active by `--margin` on NDCG@5 AND MRR).
7. **Reveal test once** at PR close. Any iteration triggered by a test-split number is cheating.

## Non-negotiables

- **Never tune on test.** Iteration informed by test metrics invalidates test as a held-out benchmark; the only remedy is a new test fingerprint, which is PR-visible.
- **Never skip Tier 1 to save time.** Skipping T1 → bugs reach remote → +5 min. Skipping T2 → bugs reach alpha → +60 min. The math never favors skipping.
- **Root-cause over local patch.** A stop-phrase YAML entry that hides one bad entity is a workaround. A provenance gate in `resolve_entities.py` is a fix. Prefer the fix. Seed YAMLs are build-time defaults, not a runtime hot-fix surface.
- **Don't mutate alpha shared state by hand** (direct `psql UPDATE`, `kubectl exec` writes). Shadow-env work, SQL migrations, and pipeline `enrich` stage are the supported paths. Hotfixes via `kubectl exec psql` cannot be reproduced in PR review.
- **Monitor long jobs with Monitor, not sleep loops.** Arm both a log-tail monitor and a coarse workflow-status monitor for long deploys — different failure modes.

## Quick cheat-sheet

```bash
# Tier 1
cd pipeline && uv run pytest tests/ --ignore=tests/smoke_pipeline.py --ignore=tests/bdd -q
./gradlew :services:<name>:test
cd frontend && npm run build

# Eval round (after deploy)
EVAL_DIR="data/eval/$(date +%Y%m%d-%H%M)"
uv run python pipeline/src/run_eval_queries.py --queries data/eval/queries.csv --gateway-url http://<ALPHA_NODE_IP>:30080/graphql --output "$EVAL_DIR" --limit 20
uv run python pipeline/src/compute_eval_metrics.py --eval-dir "$EVAL_DIR" --hide-test
uv run python pipeline/src/inspect_eval_failures.py --eval-dir "$EVAL_DIR" --worst-n 10
uv run python pipeline/src/eval_graduation_gate.py --metrics "$EVAL_DIR/metrics.json" --splits val --margin 0.01

# Full alpha validation (pre-merge only)
gh workflow run non-local-integration.yml --ref "$(git branch --show-current)" \
    -f deploy=true -f run_pipeline=true -f corpus_profile=homelab_full \
    -f run_training=true -f run_smoke=true
```

## Related references

- `memory/feedback_progressive_testing.md` — tier details + fail-pattern table.
- `memory/local_validation_macs.md` — the two Mac hosts and their setup.
- `memory/alpha_access.md` — alpha SSH/kubectl, NodePorts, common housekeeping.
- `docs/eval/README.md` — eval protocol in depth.
- `docs/eval/TEST_FINGERPRINT.txt` — locked test-set fingerprint.
