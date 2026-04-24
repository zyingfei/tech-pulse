# QualityOps E — Gateway replay runner + sweep unification

**Depends on:** A, C.
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. `services/gateway/src/test/java/com/techpulse/gateway/quality/BrowserQualityReplay.java`
   — JUnit test that loads `quality/fixtures/gateway-linking/**/*.json`
   via the `capture-fixture.schema.json` + `linking-fixture.schema.json`
   shapes, replays each through `BrowserFacadeService.annotate`, and
   asserts the fixture's `expect` block
   (`expectedAnchors`, `forbiddenAnchors`, `maxForbiddenAnchors`,
   `minExpectedAnchorRecall`). Emit suite output as `quality-run/v1`
   JSON at `build/quality-reports/gateway-linking.json`.
2. Update the two existing sweep harnesses
   (`BridgeFilterSweepEval`, `MentionClassifierSweepEval`) so they
   also emit `quality-run/v1` JSON (in addition to the current
   stdout matrix). No fixture change — workstream C keeps the YAMLs
   in place.
3. A small adapter `ObservationTestObservationRegistry` so the
   replay can assert that the expected span tree
   (`techpulse.browser.annotate.*`) is produced on every fixture —
   closes the loop with the tracing work from PRs #102/#139/#142/#143.
4. Register both in `quality/registry.yaml` under the Tier 1 block
   (replace the placeholder `gateway_linking_replay` entry).

## Acceptance

- `./gradlew :services:gateway:test --tests '*BrowserQualityReplay*'`
  loads every `quality/fixtures/gateway-linking/**/*.json`, fails
  fast on any unmatched expected anchor or any forbidden anchor
  above `maxForbiddenAnchors`.
- Both sweeps emit valid `quality-run/v1` JSON.
- Running `scripts/quality/run.sh --tier 1` picks up all three.

## Non-goals

- Do not refactor `BrowserFacadeService` or
  `EntityLinkingService`. Replay wraps, does not modify.
- No new behavior flags; this workstream is instrumentation only.
