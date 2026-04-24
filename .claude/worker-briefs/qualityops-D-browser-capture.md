# QualityOps D — Browser capture + e2e harness

**Depends on:** A, C.
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. `techpulse-browser-companion/src/quality/capture.ts` — Playwright
   runner that loads the unpacked extension against a list of golden
   URLs (from `quality/fixtures/browser-capture/`), clicks
   "Analyze this page", and serializes the resulting snapshot +
   analysis output into the fixture's JSON file. Used to refresh
   golden snapshots when the capture pipeline changes.
2. `techpulse-browser-companion/src/quality/replay.ts` — upgrade the
   existing TS replay harness to consume the `quality/fixtures/` tree
   and emit `quality-run/v1` suite output. Replaces hand-written test
   cases with the fixture-driven flow.
3. `techpulse-browser-companion/src/quality/e2e.ts` — Playwright e2e
   that loads a fixed set of pages, asserts panel state
   (`ready|partial|empty|blocked`) matches the fixture's
   `expect.outcome`, and uploads screenshots to
   `quality/reports/<runId>/`.
4. npm scripts: `quality:capture`, `quality:replay`, `quality:e2e`.
5. Wire the new commands into `quality/registry.yaml` (replacing the
   placeholder `browser_capture_replay` entry).

## Acceptance

- `npm run quality:capture -- --suite golden` refreshes all
  `quality/fixtures/browser-capture/**/snapshot.json` from the real
  URLs (requires network).
- `npm run quality:replay` runs offline (no network, no Chrome)
  against the captured snapshots, emits a `quality-run/v1` report
  under `quality/reports/<runId>/`.
- `npm run quality:e2e` (locally) loads the extension, passes on
  the `article-ready` and `partial-results` fixtures, correctly
  reports panel state for `index-blocked`.
- All three commands exit non-zero on regression.

## Non-goals

- No backend code changes.
- No ranking or extraction logic changes — purely a harness upgrade.
