# QualityOps B — Report schema + unified CLI

**Depends on:** A (this planning PR).
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. `quality/schemas/quality-run.schema.json` — JSON Schema for the
   `quality-run/v1` report shape documented in
   `docs/architecture/browser-qualityops-v1.md` §P2. Validates with
   `ajv` (already a companion dev dep) or any standard JSON Schema
   tool.
2. `quality/schemas/capture-fixture.schema.json` +
   `quality/schemas/linking-fixture.schema.json` — fixture schemas.
3. `scripts/quality/run.sh` — top-level dispatcher. Reads
   `quality/registry.yaml`, takes `--tier N` or `--suite <name>`,
   runs the matching commands, aggregates outputs into one
   `quality-run/v1` report at `quality/reports/<runId>/report.json`.
4. `scripts/quality/replay.sh` — `--baseline <ref> --candidate <ref>`.
   Runs offline suites for both refs, produces a diff report with a
   `regressions[]` section.
5. `scripts/quality/report.sh` — consumes `quality/reports/<runId>/`
   and emits a Markdown summary suitable for PR bodies.
6. npm scripts in `techpulse-browser-companion/package.json`:
   `quality:fast`, `quality:replay`, `quality:report`. Each is a
   thin shim that calls the `scripts/quality/*.sh` equivalents (so
   they work whether invoked from the companion dir or repo root).
7. Top-level package.json at repo root (if it exists) or a Makefile
   target that exposes `make quality-fast` / `make quality-replay` as
   an alternative entry point for non-node workflows.

## Acceptance

- `bash scripts/quality/run.sh --tier 0` runs all four Tier-0 suites
  listed in `registry.yaml` and writes a `quality-run/v1` report.
- `bash scripts/quality/replay.sh --baseline main --candidate HEAD`
  runs Tier 0+1 for both refs, emits a diff report.
- `ajv validate -s quality/schemas/quality-run.schema.json -d
  quality/reports/<runId>/report.json` passes.
- Fail-loud on missing registry entries. Fail-loud on schema
  violations.
- Existing sweep harness output (JUnit XML from the two gateway
  sweeps) gets converted into `quality-run/v1` suite entries by the
  aggregator — no need to rewrite the sweeps themselves in this
  workstream.
- `npm run quality:fast` completes in under 2 minutes on a typical
  dev machine when no alpha deploy is involved.

## Non-goals (hand off to other workstreams)

- New fixture files → workstream C.
- Browser e2e / capture harness → workstream D.
- Gateway replay runner (the `BrowserQualityReplay` suite) →
  workstream E.
- Alpha scripts → workstream H.
- CI wiring → workstream I.

## Coding discipline

- Bash for dispatchers; keep them POSIX-ish. No new JS/TS apps.
- JSON Schema draft 2020-12.
- If any suite output today doesn't match `quality-run/v1`, write a
  *converter* in the aggregator rather than modifying the suite
  itself — that minimizes blast radius.
