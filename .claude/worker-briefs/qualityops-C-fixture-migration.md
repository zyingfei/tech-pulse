# QualityOps C — Fixture normalization + migration

**Depends on:** A.
**Integration branch:** `feat/browser-qualityops-spine`.

## Inventory (before migration)

Scattered fixtures today:

- `services/gateway/src/test/resources/eval/bridge-filter-fixtures.yaml`
- `services/gateway/src/test/resources/eval/mention-classifier-fixtures.yaml`
- `techpulse-browser-companion/src/quality/replay.ts` (existing TS
  harness with hand-written test cases)
- Ad-hoc JSON payloads in `tests/e2e/fixtures/`
- `data/seeds/curated_*.yaml` (catalog, not quality fixtures, but the
  invariant test covers them)

## Deliverables

1. `quality/fixtures/browser-capture/`
   - `github-readme.json`
   - `hn-item.json`
   - `hn-index.json`
   - `docs-reference.json`
   - `api-reference.json`
   - `release-note.json`
   - `article-longform.json`
2. `quality/fixtures/gateway-linking/`
   - Migrated subset from the existing YAML sweep fixtures, converted
     to the new JSON-with-header shape (§"Fixture standard" in the
     architecture doc). Keep the YAML in place too; gateway sweeps
     continue to read the YAML — workstream E handles the bridge.
   - Add `cadence-ambiguity.json` and
     `pytorch-readme.json` + `common-word-aliases.json` as new
     gateway-linking cases not yet covered by sweeps.
3. `quality/fixtures/ui-e2e/`
   - `article-ready.json`
   - `index-blocked.json`
   - `partial-results.json`

Each fixture follows the §"Fixture standard" JSON shape. Every entry
must validate against `quality/schemas/capture-fixture.schema.json`
or `linking-fixture.schema.json` (authored in workstream B —
coordinate).

## Scope discipline

- **No production-code change** in this workstream. Fixtures only.
- Do NOT delete the existing YAML sweep fixtures — E migrates the
  runner; C seeds the new tree.
- Do NOT add new stopword lists to production code — expectations go
  in fixture `expect` blocks.

## Acceptance

- All fixtures validate against schemas (workstream B validator
  runs green).
- `quality/registry.yaml` entries pointing at
  `quality/fixtures/**/*.json` all resolve.
- Fixture content reflects real historical regressions (cite the PR
  numbers they protect against in fixture notes field).
