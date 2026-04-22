# Browser Companion — Active/Shadow Integration Design

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-22
> **Related:** [System Architecture](./system-architecture.md) · [Browser Companion MVP design (PR #71)](./chrome-extension.md) · bd `tech-pulse-d5e`
> **Depends on:**
> 1. Browser Companion MVP server-side endpoints from PR #71 (see below for exactly which sections).
> 2. Active/Shadow work pack's **PR 1** (registry migration + new tables). Work pack files: `imports/active_shadow_artifacts/*` — pending import at the repo's `imports/` convention.
> **Scope:** This document covers only the **Active/Shadow integration layer** for the Browser Companion. The thin REST contract, NER, graph relations, history, events batching, and deep-link work all live in PR #71 and are treated here as existing infrastructure.

## 1. Context

PR #71 ships the Browser Companion's MVP backend: three REST endpoints (`/api/browser/config`, `/api/browser/annotate-page`, `/api/browser/events:batch`), server-side NER, relations lookup, deduplicated "seen before" history, and deep-link param support. At that scope the Browser Companion is already useful — it annotates pages, shows alternatives, and its engagement events feed the existing Redis session boost and nightly retrain.

What PR #71 deliberately does **not** ship (per its §0 Implementation Boundary): the `recommendations[]` list inside `annotate-page`, and any of the Active/Shadow scoring contract. That's this document.

What this PR adds on top:

- A ranked `recommendations[]` list in the `annotate-page` response, produced by scoring the matched entities against an **active scorer resolved per Browser Companion surface + model family**, not by reusing `discover`'s scorer.
- A **fail-open** contract: if the scorer errors, the response still carries entities/alternatives/contrastive/history — `recommendations[]` degrades to an empty list with `metadata.scorerFallback=true`.
- **Silent shadow** plumbing: when a shadow model is registered for `(browser_sidepanel, browser_ranker)` and `shadow_sampling_policy` is enabled, every sampled annotate-page request produces one `shadow_eval_observation` row; the user-visible response is identical to the active-only path.
- No extension changes. All of this is server-side; the Browser Companion keeps speaking the same thin `/api/browser/*` contract from PR #71.

The design follows the Active/Shadow work pack specs verbatim (see §10 Cross-References).

## 2. Prerequisites

This PR is **not mergeable** until both of the following are on `main`:

1. **PR #71 — Browser Companion MVP server-side.** Provides:
   - `POST /api/browser/annotate-page` controller with the entity / alternatives / contrastive / seen-before response (no `recommendations[]` yet).
   - `ExtractEntities` gRPC, `GetUserHistoryByEntity` gRPC, V17 user-event index, deep-link params.
   - CORS configured for `chrome-extension://*` on `/api/browser/*`.
2. **Active/Shadow work pack — PR 1 (Registry migration and DAO).** Provides:
   - `model_registry_entry` columns: `surface_scope`, `model_family`, `runtime`, `slot`, `feature_schema_hash`, etc.
   - `UNIQUE (surface_scope, model_family, slot) WHERE slot IN ('active', 'shadow')`.
   - New tables: `model_slot_transition`, `shadow_eval_observation`, `shadow_sampling_policy`.
   - Backfill of legacy `status` into `slot`.
   - See the draft SQL at `imports/active_shadow_artifacts/02_model_registry_and_shadow_observation.sql`.

If work pack PR 1 ships with a different migration version than its draft, this design's seeds go through `admin-control` at runtime — no new Flyway migration needed on our side.

## 3. Design Decisions

1. **Extension never chooses a scorer.** Per `01_active_shadow_implementation_spec.md` §8: the Browser Companion surface uses the active scorer only. The extension never sets `scorer`, `includeShadow`, or an explicit `model_id`. The server resolves the scorer internally by `(surface_scope='browser_sidepanel', model_family='browser_ranker', slot='active')`.
2. **Silent shadow is a server-side toggle.** Enabling shadow for this surface is an `admin-control` call (`PUT /internal/admin/shadow/policy`; see `03_admin_model_control_openapi.yaml`) — it does not require redeploying the gateway or changing the `/api/browser/annotate-page` contract.
3. **Developer compare is not production shadow.** Compare mode is a debug render shape for human inspection (active + shadow returned together). It is never reachable from the extension; only reachable via the direct GraphQL `discoverTechnologies` with `includeShadow: true` from an authorized internal client.
4. **Scorer failure never fails the user request.** Per work pack spec §13 and runtime-interfaces §4: if active scorer resolution or ranking throws, the `annotate-page` endpoint still returns a full response sans `recommendations[]`, with `metadata.scorerFallback=true`. Shadow failures are logged to `shadow_eval_observation.error_json` and never affect the active-facing response.
5. **Same pool, same features, different scorers.** Per work pack spec §6: candidate generation and feature hydration run once per request. Active and shadow both score the identical `CandidateSet` + `FeatureMap`, producing a hash (`sha256(join(sorted(candidate_ids), '|'))`) that both observations share. Anything else is comparing two pipelines, not two scorers.

## 4. Contract Additions to `annotate-page`

### 4.1 Response additions (PR #71's response shape stays; these fields are appended)

```json
{
  "schemaVersion": "v1",
  "entities": [ /* unchanged from PR #71 */ ],
  "recommendations": [
    {
      "entityId": "timescaledb",
      "canonicalName": "TimescaleDB",
      "score": 0.88,
      "reasonCodes": ["semantic_match"]
    }
  ],
  "metadata": {
    "requestId": "uuid",
    "generatedAt": "2026-04-22T13:00:00Z",
    "surfaceScope": "browser_sidepanel",
    "modelFamily": "browser_ranker",
    "modelVersion": "baseline-linear-v1",
    "scorerFallback": false
  }
}
```

Field semantics:

- `recommendations[]` — up to N (default 10) active-scorer-ranked entities seeded by the detected entities on the page; ordered by score desc. Empty array when `scorerFallback=true`.
- `metadata.surfaceScope` / `metadata.modelFamily` — fixed strings for Browser Companion requests; always `"browser_sidepanel"` / `"browser_ranker"`.
- `metadata.modelVersion` — the `model_id` of the active slot that actually scored. Reflects runtime resolution, not config intent.
- `metadata.scorerFallback` — `true` when the scorer failed and the response degraded; `false` when scoring succeeded. The extension may show a small "recs unavailable" affordance when true, but MVP can ignore this field.

### 4.2 Server-side fan-out, step 4 (layered on top of PR #71's steps 1–3)

After PR #71's existing steps 1 (ExtractEntities), 2 (GetRelatedTechnologies + contrastive), and 3 (GetUserHistoryByEntity) complete, add:

```
4. (Optional, fail-open) Recommendation fan-out:
   candidates = candidateProvider.generate(matchedEntityIds, request)
   features   = featureHydrator.hydrate(candidates, request)
   activeKey  = ScorerResolutionKey(
                  surfaceScope = "browser_sidepanel",
                  modelFamily  = "browser_ranker",
                  slot         = ACTIVE)
   active     = scorerFactory.resolveSlot(activeKey, features.schemaHash)
   try:
     activeResult = rank(candidates, features, active)
     recommendations = activeResult.topN(limit = 10)
   catch:
     log fallback; recommendations = []; scorerFallback = true
   if shouldRunSilentShadow(request):
     shadowKey = ScorerResolutionKey(browser_sidepanel, browser_ranker, SHADOW)
     try:
       shadow = scorerFactory.resolveSlot(shadowKey, features.schemaHash)
       shadowResult = rank(candidates, features, shadow)
       shadowObservationRecorder.record(request, candidates, activeResult, shadowResult)
     catch as ex:
       shadowObservationRecorder.recordFailure(request, activeResult, ex)
   // shadow output is never attached to the response body
```

Invariants:

- Same `candidates` and same `features` drive both the active and shadow scoring. This is the load-bearing invariant of shadow eval — if either path re-generates candidates, the observation is worthless.
- Shadow scoring is wrapped in try/catch and its failures are recorded but never propagated upward.
- Active scorer resolution itself can fall back to `LinearScorer` when an ONNX artifact is missing or the feature schema hash doesn't match; that fallback is transparent at the contract boundary (reflected only in `metadata.modelVersion`).

## 5. Backend Work

### 5.1 Seed `browser_sidepanel` + `browser_ranker`

- `taxonomy_term` inserts for `surface_scope='browser_sidepanel'` and `model_family='browser_ranker'`. Delivered as:
  - A new Flyway migration on the `entity-catalog` stream if the work pack's registry migration is already on main, OR
  - An admin-control bootstrap call at service startup if the work pack prefers runtime seeding.
- `model_registry_entry` row: register LinearScorer at `(surface_scope='browser_sidepanel', model_family='browser_ranker', slot='active', runtime='linear')`, reusing the existing LinearScorer artifact. Feature schema hash matches the currently-active `discover` LinearScorer's hash.
- `shadow_sampling_policy` row: `(surface='browser_sidepanel', family='browser_ranker', enabled=false, sample_rate=0.0)`. Off until a shadow challenger is registered and validated.

### 5.2 Wire `DiscoverTechnologies` (or the equivalent internal orchestrator) into annotate-page

- Whichever service owns the ranking orchestrator (`recommendation` per current architecture) exposes a method that accepts `(candidateSeed, surfaceScope, modelFamily, visitorId, sessionId)` and returns ranked recommendations + metadata.
- Gateway's `BrowserAnnotateController` (PR #71) gains a new step that calls this method after the PR #71 steps and attaches `recommendations[]` + scorer metadata to the response.
- Scorer resolution goes through the `ScorerFactory` interface in `04_scoring_runtime_interfaces.md` §3. If that interface doesn't exist yet in tech-pulse, the work pack's PR 3 introduces it; coordinate if this PR lands before work pack PR 3.

### 5.3 Silent shadow recording path

- `ShadowObservationRecorder` (interface sketch in `04_*.md` §6) writes rows into `shadow_eval_observation`. Fields populated by annotate-page:
  - `request_id` — the `metadata.requestId` returned to the client.
  - `surface_scope = 'browser_sidepanel'`, `model_family = 'browser_ranker'`.
  - `active_model_id` / `shadow_model_id` — from the resolved scorers.
  - `candidate_set_hash` — `sha256(join(sorted(candidate_ids), '|'))`.
  - `active_ranked_ids_json` / `shadow_ranked_ids_json`, `active_scores_json` / `shadow_scores_json`.
  - `active_latency_ms` / `shadow_latency_ms`.
  - `clicked_entity_id` / `click_rank_active` / `click_rank_shadow` — backfilled later from `user_event` joining on `request_id` (if present in the event payload). Not written at annotate-page time.

### 5.4 Silent shadow sampling policy

- Per-`(surface, family)` row in `shadow_sampling_policy`.
- Sampling is **deterministic** per request id or visitor id (per `04_*.md` §5), not random. This keeps consistent users in or out of the sampled set so latency and rank observations reuse the same population.
- Recommended initial config once a challenger is registered: `enabled=true, sample_rate=0.05, max_extra_latency_ms=200`.
- The `recommendation` service should short-circuit the shadow path when `max_extra_latency_ms` is about to be exceeded, record a `timeout` failure in `shadow_eval_observation`, and return the active result unaffected.

## 6. File Layout

```
services/recommendation/.../scoring/ScorerFactory.java                      # interface per 04_*.md §3 (coordinate with work pack PR 3)
services/recommendation/.../scoring/LinearScorer.java                       # existing — re-registered under (browser_sidepanel, browser_ranker, active)
services/recommendation/.../scoring/RankingOrchestrator.java                # extends existing orchestrator with shadow-wrap try/catch per 04_*.md §4
services/recommendation/.../shadow/ShadowObservationRecorder.java           # NEW interface impl
services/recommendation/.../shadow/ShadowSamplingPolicyProvider.java        # NEW — deterministic per-request sampling

services/gateway/.../rest/BrowserAnnotateController.java                    # +step 4 in fan-out, +recommendations[] + metadata
services/gateway/.../rest/dto/BrowserAnnotatePageResp.java                  # +recommendations, +surfaceScope/modelFamily/modelVersion/scorerFallback

services/entity-catalog/.../db/migration/V??__Seed_Browser_Sidepanel.sql    # NEW — taxonomy_term + model_registry_entry + shadow_sampling_policy seeds
                                                                             # version coordinates with work pack PR 1

imports/active_shadow_artifacts/                                            # [pending separate import] — cited throughout this design
```

Explicitly **not** in this PR:

- The `model_registry_entry` schema expansion itself, `shadow_eval_observation` / `shadow_sampling_policy` table creation, and the admin-control API for register/promote/archive/slots/shadow-policy. All of that is the Active/Shadow work pack's PR sequence (PR 1–4 in `01_*.md` §14).
- Changes to `/api/browser/*` contract surface other than the response-body additions in §4.1.
- Any extension repo changes. The Browser Companion (external repo `techpulse-browser-companion`) consumes the new `recommendations[]` field optionally; absence of it is already a valid state in PR #71's contract.

## 7. Verification

### 7.1 Pre-deploy

- `./gradlew :services:recommendation:test :services:gateway:test :services:entity-catalog:test` — all green.
- Contract test: feed a known page into annotate-page, assert response schema matches §4.1 (entities + recommendations + metadata fields).
- Unit test: `ScorerFactory.resolveSlot(browser_sidepanel, browser_ranker, ACTIVE)` returns the seeded LinearScorer entry.
- Unit test: synthetic scorer failure → response has `recommendations: []`, `metadata.scorerFallback=true`, HTTP 200 (not 5xx).
- Unit test: shadow failure → response unchanged, `shadow_eval_observation.error_json` populated.

### 7.2 On alpha

1. **Slot listing.** `curl https://<alpha>/internal/admin/models/slots?surfaceScope=browser_sidepanel&modelFamily=browser_ranker` — returns the LinearScorer entry in `active`, `null` in `shadow`.
2. **Recommendations populated.** Call `POST /api/browser/annotate-page` with a known-tech page. Response now includes `recommendations[]` with 5–10 entries and `metadata.modelVersion` matching the active LinearScorer's `model_id`. `scorerFallback=false`.
3. **Session boost survives.** Emit a few `click` events for one of the recommended entities via `/api/browser/events:batch` with `sessionId=X`. Replay annotate-page with the same `sessionId=X`. The boosted entity's rank in `recommendations[]` improves vs. a cold session. Cross-check `discoverTechnologies(sessionId=X, debug: true, surface: 'browser_sidepanel')` directly via GraphQL — `debug.featureValues` shows positive `session_boost`.
4. **Scorer fail-open (real).** Register a deliberately broken ONNX model into `(browser_sidepanel, browser_ranker, active)`. Call annotate-page. Response still contains entities/alternatives/contrastive/history; `recommendations: []`, `metadata.scorerFallback=true`, HTTP 200. Revert the registry change; subsequent call is healthy again.
5. **Silent shadow, full sample.** Register a second LinearScorer (or any working model) into `(browser_sidepanel, browser_ranker, shadow)`. Toggle `shadow_sampling_policy(browser_sidepanel, browser_ranker, enabled=true, sample_rate=1.0)` via `PUT /internal/admin/shadow/policy`. Call annotate-page twice. Response bodies are byte-identical to the non-shadow path at the top level. Two rows appear in `shadow_eval_observation` with non-null `active_model_id`, `shadow_model_id`, matching `candidate_set_hash`, populated ranking arrays + latencies.
6. **Silent shadow, sampled off for a request.** Toggle `sample_rate=0.0`. Annotate-page calls produce no new `shadow_eval_observation` rows; active path unchanged.
7. **Observation join.** After step 3, inspect `shadow_eval_observation` for the requests from step 3 — `clicked_entity_id`, `click_rank_active`, `click_rank_shadow` should backfill once the event-join job runs (coordinate with work pack PR 4).

## 8. Risks

- **Landing before work pack PR 1.** This PR cannot deploy without the expanded `model_registry_entry` schema and the new tables. *Mitigation:* CI contract test ensures presence of the `slot` column and the observation/policy tables before the gateway bean wires up — missing migration → startup failure with a clear message.
- **Scorer resolution performance.** Every annotate-page call hits the scorer resolver. On a per-request basis this is <1 ms if cached. *Mitigation:* cache resolved `ResolvedScorer` per `(surface, family, slot, feature_schema_hash)` for 30 s; invalidate on slot transitions via an admin-control event bus or periodic re-read.
- **Shadow path extending tail latency.** Even with `max_extra_latency_ms`, p99 can drift. *Mitigation:* shadow runs on a bounded virtual-thread pool separate from the active path; it cannot steal active's pool. Shadow latency is recorded per-request and visible in `admin-control/shadow/observations/summary`.
- **Candidate set drift.** If the orchestrator ever regenerates candidates inside the shadow branch (e.g. a lazy provider), shadow observations become noise. *Mitigation:* the `CandidateSet` and `FeatureMap` are passed by reference into both `rank(...)` calls; a unit test on the orchestrator asserts both calls receive identical pointers.
- **Fail-open hiding breakage.** If the scorer is *always* falling back, users lose recommendations silently and `metadata.scorerFallback` is the only signal. *Mitigation:* gateway emits a counter `browser.annotate.scorer_fallback` to Prometheus; alert at >5% over 15 min on any `browser_sidepanel` traffic window.
- **Semantics drift between Browser Companion and Discover.** As `browser_ranker` and `discover_ranker` are separate families, a future shadow challenger promoted on one must not silently affect the other. *Mitigation:* the unique index `(surface_scope, model_family, slot)` in work pack PR 1 enforces isolation at the registry level; the admin API (`03_*.yaml` / `PromoteModelRequest`) requires an explicit `(surfaceScope, modelFamily)` on promote.

## 9. Rollout

1. Land work pack PR 1 (registry migration) on `main`.
2. Land PR #71 (Browser Companion MVP server-side) on `main`.
3. Merge this PR. Immediately: the seed migration registers LinearScorer at `(browser_sidepanel, browser_ranker, active)`; `shadow_sampling_policy` is disabled; annotate-page starts returning `recommendations[]` backed by LinearScorer. No shadow activity yet.
4. Register the first ML challenger at `(browser_sidepanel, browser_ranker, shadow)` via admin-control `POST /models/register` + `POST /models/promote` with `targetSlot=shadow`.
5. Enable sampling: `PUT /internal/admin/shadow/policy` with `enabled=true, sample_rate=0.05`.
6. Observe `shadow_eval_observation` for a week; evaluate divergence, latency, click-rank gap per work pack §11 promotion gates.
7. Graduate via `POST /internal/admin/models/promote` with `targetSlot=active, keepPreviousActiveAsShadow=true`. Previous LinearScorer moves to `shadow` slot for rollback safety.

## 10. Cross-References

- **PR #71 — Browser Companion MVP design:** `docs/architecture/chrome-extension.md` — the underlying MVP this PR layers on top of. See §5 (Endpoint Contracts) for the `annotate-page` response shape this PR extends, and §0 (Implementation Boundary) for what PR #71 deliberately defers to this follow-up.
- **bd `tech-pulse-d5e`:** tracks the external `techpulse-browser-companion` extension repo — consumes this PR's `recommendations[]` response additions optionally.
- **Active/Shadow Recommendation Serving work pack** (pending import at `imports/active_shadow_artifacts/`):
  - `00_README.md` — three-mode summary.
  - `01_active_shadow_implementation_spec.md` — full spec; §4 scoped resolution, §6 request-time flow, §8 Browser Companion semantics, §11 promotion gates, §13 failure behavior, §14 PR sequence.
  - `02_model_registry_and_shadow_observation.sql` — the registry migration this PR depends on.
  - `03_admin_model_control_openapi.yaml` — register/promote/archive/slots/shadow-policy/observations-summary.
  - `04_scoring_runtime_interfaces.md` — Java runtime interfaces; §3 ScorerFactory, §4 RankingOrchestrator, §5 sampling, §6 observation recorder, §7 browser façade contract.
  - `06_acceptance_tests.md` — §5 Browser Companion gates enforced here.
- **Earlier Shadow plan** (superseded): `TechPulse_Active_Shadow_Mode_Plan.docx`.
