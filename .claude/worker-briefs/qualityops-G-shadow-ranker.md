# QualityOps G — Shadow ranker standardization

**Depends on:** B, E.
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. Define a conceptual ranker interface in
   `services/gateway/src/main/java/com/techpulse/gateway/browser/ranking/`:
   - `CandidateProvider` → `CandidateSet`
   - `FeatureExtractor` → `FeatureMap`
   - `Ranker` → `RankedCandidates`
   - `PolicyGate` → `SurfaceableCards`
   Keep existing code paths as the concrete `deterministic_v1`
   implementation of each interface. No behavior change.
2. Add `ml_ltr_v0` as a **shadow** implementation — can be a stub
   that just returns the deterministic output plus a `score + noise`
   perturbation, or an actual LTR model if one is already trained.
   The only requirement is that it implements the same interface
   and writes `shadowScores[]` to the annotate response when the
   `browser.ranking.shadow.enabled=true` flag is set.
3. Extend `BrowserAnnotationResponse` DTO with a `rankers` block:
   ```json
   {
     "rankers": {
       "active": "deterministic_v1",
       "shadow": "ml_ltr_v0",
       "activeScores": [],
       "shadowScores": [],
       "rankDiff": []
     }
   }
   ```
   Only populated when the flag is set.
4. Register Micrometer Observations
   `techpulse.browser.ranking.active` +
   `techpulse.browser.ranking.shadow` so tracing (PR #102 family)
   captures the fan-out.

## Acceptance

- With flag off (default): response shape unchanged; no new spans.
- With flag on: response includes `rankers.shadowScores`; Tempo
  shows the two ranking observations under each
  `techpulse.browser.annotate` parent.
- Gateway test suite green.
- `quality/registry.yaml` updated: add a
  `gateway_ranking_shadow_diff` suite that asserts the
  active-vs-shadow diff stays within a tolerance on the golden
  corpus.

## Non-goals

- Do not move the shadow ranker to active in this PR. Promotion
  gates are documented in
  `docs/architecture/browser-qualityops-v1.md` §"ML promotion gates".
- Do not train a new model; use a placeholder if one isn't already
  trained.
