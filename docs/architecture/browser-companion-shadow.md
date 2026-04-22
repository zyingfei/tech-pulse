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
   - **Pinned baseline:** the response schema + pseudocode this PR layers on top of is the one described in `docs/architecture/chrome-extension.md` as of PR #71 commit **`fed522a`** (the commit that introduces §0 Implementation Boundary). If PR #71's implementation diverges from that baseline before this PR merges, rebase + re-verify §4.1 additive-compatibility before merging. Contract test in this PR's implementation must assert PR #71's response shape is a strict subset of the shape declared in §4.1 here — no field renames, no type changes, no semantic drift on existing fields.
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
4. **Scorer failure never fails the user request — end-to-end fail-open, not just at ranking.** Per work pack spec §13 and runtime-interfaces §4: if *any* step in the recommendation fan-out throws or times out — candidate generation, feature hydration, scorer resolution, active ranking, or the shadow sub-path — the `annotate-page` endpoint still returns entities/alternatives/contrastive/history, with `recommendations: []` and `metadata.scorerFallback=true`. See §4.3 for the precise pseudocode boundary. Shadow failures are additionally logged to `shadow_eval_observation.error_json`.
5. **Same pool, same features, different scorers.** Per work pack spec §6: candidate generation and feature hydration run once per request. Active and shadow both score the identical `CandidateSet` + `FeatureMap`. Cross-observation comparison validity requires matching `(candidate_set_hash, feature_schema_hash, policy_version, surface_scope, model_family)` — all persisted as separate columns on `shadow_eval_observation` per `02_*.sql`. Grouping or aggregating shadow observations by `candidate_set_hash` alone is unsafe; downstream analysis must filter the full tuple. See §5.3.

## 4. Contract Additions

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

### 4.2 `events:batch` addendum — `requestId` correlation

Silent shadow evaluation is only useful if the engagement event that follows an annotate-page response can be joined back to the `(active_model_id, shadow_model_id, candidate_set)` that produced it. PR #71's events:batch payload has no field that carries that correlation today — per Codex's adversarial review, that makes `clicked_entity_id` / `click_rank_active` / `click_rank_shadow` in `shadow_eval_observation` mostly null in practice, which corrupts the promotion-gate data.

This PR extends the events:batch contract (on top of PR #71's schema) with a mandatory correlation field whenever the event is causally tied to a prior annotate-page response:

```json
{
  "events": [
    {
      "visitorId": "<UUID>",
      "sessionId": "<UUID>",
      "eventType": "view | click | dwell",
      "entityId": "postgres",
      "occurredAt": "2026-04-22T13:00:00Z",
      "source": "extension",
      "requestId": "<uuid from metadata.requestId of the annotate-page response this event references>",
      "payloadJson": "{...}"
    }
  ]
}
```

- `requestId` is **required** on events where `entityId` is in the entity set of a prior annotate-page response (all `view`/`click`/`dwell` on panel items). For events that aren't tied to a specific annotate-page response (e.g. extension settings changes, a future `search` event) it MAY be omitted.
- The extension stores `metadata.requestId` from each annotate-page response and echoes it back on any event originating from that panel. The panel's lifetime is short enough (one page, one annotate-page response) that holding the requestId in component state is sufficient.
- Server-side, events:batch persists `requestId` as a new column on `user_event` (or into `payload_json` with a contract test that asserts presence; the column is preferable for query performance — coordinate with the streaming-signal owner). Contract test: submit an event missing `requestId` for a known annotate-page response → 400 Bad Request with a machine-readable reason.

Rollout coordination: PR #71 currently doesn't define this field. Either (a) PR #71 accepts the field as optional in its initial merge and this PR flips it to required, or (b) this PR's events:batch amendment lands after PR #71 with a schema-version bump. Favor (a) — a no-op optional addition costs nothing in PR #71 and removes rollout risk.

### 4.3 Server-side annotate-page fan-out, step 4 (layered on top of PR #71's steps 1–3)

After PR #71's existing steps 1 (ExtractEntities), 2 (GetRelatedTechnologies + contrastive), and 3 (GetUserHistoryByEntity) complete, add:

```
4. (Optional, fail-open end-to-end) Recommendation fan-out:
   recommendations = []
   scorerFallback  = false
   try (with bounded timeout T_rec, default 300 ms):
     candidates = candidateProvider.generate(matchedEntityIds, request)
     features   = featureHydrator.hydrate(candidates, request)
     activeKey  = ScorerResolutionKey(
                    surfaceScope = "browser_sidepanel",
                    modelFamily  = "browser_ranker",
                    slot         = ACTIVE)
     active       = scorerFactory.resolveSlot(activeKey, features.schemaHash)
     activeResult = rank(candidates, features, active)
     recommendations = activeResult.topN(limit = 10)

     if shouldRunSilentShadow(request):
       try (with bounded timeout T_shadow, default shadow_sampling_policy.max_extra_latency_ms):
         shadowKey    = ScorerResolutionKey(surfaceScope, modelFamily, SHADOW)
         shadow       = scorerFactory.resolveSlot(shadowKey, features.schemaHash)
         shadowResult = rank(candidates, features, shadow)
         shadowObservationRecorder.record(
           request, candidates, features, activeResult, shadowResult)
       catch (ex):
         shadowObservationRecorder.recordFailure(
           request, features, activeResult, ex)
   catch (ex):
     structuredLog(level=WARN, ex, path="annotate-page.recommendation", requestId)
     recommendations = []
     scorerFallback  = true
   // shadow output is NEVER attached to the response body
```

Fail-open boundary — **entire step 4 is inside the outer try**, not just `rank(...)`. That means `candidateProvider.generate(...)`, `featureHydrator.hydrate(...)`, `scorerFactory.resolveSlot(...)`, ranking, *and* the shadow sub-try are all degraded to `recommendations: [], scorerFallback=true` if anything throws or times out. A transient recommendation-path dependency failure never turns an annotate-page request into a 5xx — per Codex's adversarial review, narrowing the boundary to `rank(...)` alone would violate the declared contract the moment candidate generation or feature hydration breaks.

Invariants:

- Same `candidates` AND same `features` drive both the active and shadow scoring — the load-bearing invariant of shadow eval. If either path re-generates candidates or hydrates features differently, the observation is apples-to-oranges and promotion gates will mislead. The orchestrator unit test asserts both `rank(...)` calls receive identical pointers to the same `CandidateSet` / `FeatureMap` objects.
- Shadow failures never propagate. Recorded to `shadow_eval_observation.error_json`; active result returns normally.
- Active scorer resolution can itself fall back to `LinearScorer` when an ONNX artifact is missing or the feature schema hash doesn't match runtime. That inner fallback is transparent at the contract boundary (reflected only in `metadata.modelVersion`); the outer `scorerFallback=true` flag is reserved for *unrecoverable* failures in the whole step.
- Bounded timeouts: active `T_rec` (default 300 ms) protects the annotate-page p95 budget; shadow `T_shadow` comes from `shadow_sampling_policy.max_extra_latency_ms`. Exceeding either → structured timeout error, degrade or record-failure as above.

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

- `ShadowObservationRecorder` (interface sketch in `04_*.md` §6) writes one row per sampled request into `shadow_eval_observation`. Fields populated by annotate-page at request time:
  - `request_id` — the `metadata.requestId` returned to the client. Guaranteed non-null for every observation row; matches the `requestId` column on `user_event` populated via the §4.2 contract.
  - `surface_scope = 'browser_sidepanel'`, `model_family = 'browser_ranker'`.
  - `active_model_id` / `shadow_model_id` — from the resolved scorers.
  - `policy_version`, `feature_set_version`, `feature_schema_hash` — pulled from the `FeatureMap` and active ranking policy at hydration time. Required for cross-observation comparison validity (see design decision §3.5).
  - `candidate_set_hash` = `sha256(join(sorted(candidate_entity_ids), '|'))`. Identifies the candidate pool only; feature context is captured via the separate `feature_schema_hash` / `feature_set_version` columns. Aggregate analysis that compares observations across time MUST filter on the full tuple `(candidate_set_hash, feature_schema_hash, policy_version, surface_scope, model_family)` — matching on `candidate_set_hash` alone will merge apples and oranges and mislead promotion decisions.
  - `active_ranked_ids_json` / `shadow_ranked_ids_json`, `active_scores_json` / `shadow_scores_json` — preserve final rank order, not sorted IDs.
  - `active_latency_ms` / `shadow_latency_ms`.
- Fields **backfilled later** (not written at annotate-page time) via the event-join job on `user_event`:
  - `clicked_entity_id` / `click_rank_active` / `click_rank_shadow`.
  - The join is **deterministic** because events:batch now requires `requestId` on events causally tied to an annotate-page response (§4.2). Join key is `(user_event.request_id = shadow_eval_observation.request_id)`; no best-effort, no null-guessing. The join job (coordinate with work pack PR 4) emits a counter for events that arrive with `requestId` but no matching observation row — that's the observability signal for sampling drift or observation write failures.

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

services/streaming-signal/.../db/migration/V??__User_Event_RequestId.sql    # NEW — ALTER TABLE user_event ADD COLUMN request_id TEXT
                                                                             # + index on (request_id) for the join job; coordinate with streaming-signal owner
services/streaming-signal/.../UserEventConsumer.java                        # +persist events[].requestId → user_event.request_id
services/gateway/.../rest/dto/BrowserEventsBatchReq.java                    # +requestId field on each event; contract test rejects missing requestId
                                                                             # for events tied to known annotate-page responses

imports/active_shadow_artifacts/                                            # [pending separate import] — cited throughout this design
```

Explicitly **not** in this PR:

- The `model_registry_entry` schema expansion itself, `shadow_eval_observation` / `shadow_sampling_policy` table creation, and the admin-control API for register/promote/archive/slots/shadow-policy. All of that is the Active/Shadow work pack's PR sequence (PR 1–4 in `01_*.md` §14).
- The core `/api/browser/*` route surface (three endpoints, request bodies, response fields for entities/alternatives/contrastive/history) — all in PR #71. This PR **adds** `recommendations[]` + scorer metadata to annotate-page (§4.1) and **adds** `requestId` to events:batch for click-rank correlation (§4.2); both are additive with respect to PR #71's schema.
- Any extension repo changes beyond echoing `requestId` back on events. The Browser Companion (external repo `techpulse-browser-companion`) consumes the new `recommendations[]` field optionally; absence of it is already a valid state in PR #71's contract.

## 7. Verification

### 7.1 Pre-deploy

- `./gradlew :services:recommendation:test :services:gateway:test :services:entity-catalog:test :services:streaming-signal:test` — all green.
- Contract test: feed a known page into annotate-page, assert response schema matches §4.1 (entities + recommendations + metadata fields) **and** is a strict superset of PR #71's schema at the pinned baseline commit (`fed522a`).
- Contract test: events:batch rejects an event with `eventType ∈ {view, click, dwell}` and `entityId` matching a prior annotate-page response when `requestId` is absent → 400 Bad Request.
- Unit test: `ScorerFactory.resolveSlot(browser_sidepanel, browser_ranker, ACTIVE)` returns the seeded LinearScorer entry.
- Unit test — fail-open breadth. For each synthetic failure (candidate generation throws, feature hydration throws, scorer resolution throws, active `rank(...)` throws, active times out > `T_rec`) the annotate-page response has `recommendations: []`, `metadata.scorerFallback=true`, HTTP 200. Run each failure mode as its own case; a shared "scorer failure" test is insufficient per the adversarial review.
- Unit test — orchestrator candidate/feature identity. Spy on `rank(...)` and assert active and shadow receive the same `CandidateSet` and `FeatureMap` references; a divergence fails the test loudly.
- Unit test — shadow failure is silent. Shadow scorer throws → response unchanged; `shadow_eval_observation.error_json` populated with a non-empty error message; no 5xx, no log at ERROR level on the request path.

### 7.2 On alpha

1. **Slot listing.** `curl https://<alpha>/internal/admin/models/slots?surfaceScope=browser_sidepanel&modelFamily=browser_ranker` — returns the LinearScorer entry in `active`, `null` in `shadow`.
2. **Recommendations populated.** Call `POST /api/browser/annotate-page` with a known-tech page. Response now includes `recommendations[]` with 5–10 entries and `metadata.modelVersion` matching the active LinearScorer's `model_id`. `scorerFallback=false`.
3. **Session boost survives.** Emit a few `click` events for one of the recommended entities via `/api/browser/events:batch` with `sessionId=X`. Replay annotate-page with the same `sessionId=X`. The boosted entity's rank in `recommendations[]` improves vs. a cold session. Cross-check `discoverTechnologies(sessionId=X, debug: true, surface: 'browser_sidepanel')` directly via GraphQL — `debug.featureValues` shows positive `session_boost`.
4. **Scorer fail-open (real).** Register a deliberately broken ONNX model into `(browser_sidepanel, browser_ranker, active)`. Call annotate-page. Response still contains entities/alternatives/contrastive/history; `recommendations: []`, `metadata.scorerFallback=true`, HTTP 200. Revert the registry change; subsequent call is healthy again.
4b. **Broader fail-open boundary.** Inject a candidate-provider or feature-hydrator failure (feature-flag a throw for a test visitorId) and re-verify the same outcome — annotate-page returns entities/alternatives/history, `recommendations: []`, `scorerFallback=true`, HTTP 200. This is the case the original adversarial review flagged: a narrow try/catch around `rank(...)` alone would let this path 5xx.
5. **Silent shadow, full sample.** Register a second LinearScorer (or any working model) into `(browser_sidepanel, browser_ranker, shadow)`. Toggle `shadow_sampling_policy(browser_sidepanel, browser_ranker, enabled=true, sample_rate=1.0)` via `PUT /internal/admin/shadow/policy`. Call annotate-page twice. Response bodies are byte-identical to the non-shadow path at the top level. Two rows appear in `shadow_eval_observation` with non-null `active_model_id`, `shadow_model_id`, matching `candidate_set_hash`, populated ranking arrays + latencies.
6. **Silent shadow, sampled off for a request.** Toggle `sample_rate=0.0`. Annotate-page calls produce no new `shadow_eval_observation` rows; active path unchanged.
7. **Observation join — deterministic requestId path.** After step 3, inspect `shadow_eval_observation` for the requests from step 3 — `clicked_entity_id`, `click_rank_active`, `click_rank_shadow` backfill once the event-join job runs. Cross-check: `SELECT COUNT(*) FROM user_event WHERE request_id IS NOT NULL AND event_type IN ('view','click','dwell')` equals the count of events emitted from panels opened during the test window. Any events-without-requestId in that set are a contract violation that should have been rejected at events:batch — see §4.2.
8. **RequestId contract rejection.** Send an events:batch with a `click` event on an `entityId` that matches a prior annotate-page response but omits `requestId` → 400 Bad Request; no row written to `user_event`. Repeat with `requestId` present → 200 accepted, row written with `user_event.request_id` populated.

## 8. Risks

- **Landing before work pack PR 1.** This PR cannot deploy without the expanded `model_registry_entry` schema and the new tables. *Mitigation:* CI contract test ensures presence of the `slot` column and the observation/policy tables before the gateway bean wires up — missing migration → startup failure with a clear message.
- **Scorer resolution performance.** Every annotate-page call hits the scorer resolver. On a per-request basis this is <1 ms if cached. *Mitigation:* cache resolved `ResolvedScorer` per `(surface, family, slot, feature_schema_hash)` for 30 s; invalidate on slot transitions via an admin-control event bus or periodic re-read.
- **Shadow path extending tail latency.** Even with `max_extra_latency_ms`, p99 can drift. *Mitigation:* shadow runs on a bounded virtual-thread pool separate from the active path; it cannot steal active's pool. Shadow latency is recorded per-request and visible in `admin-control/shadow/observations/summary`.
- **Candidate set drift.** If the orchestrator ever regenerates candidates inside the shadow branch (e.g. a lazy provider), shadow observations become noise. *Mitigation:* the `CandidateSet` and `FeatureMap` are passed by reference into both `rank(...)` calls; a unit test on the orchestrator asserts both calls receive identical pointers.
- **Fail-open hiding breakage.** If the scorer is *always* falling back, users lose recommendations silently and `metadata.scorerFallback` is the only signal. *Mitigation:* gateway emits a counter `browser.annotate.scorer_fallback` to Prometheus; alert at >5% over 15 min on any `browser_sidepanel` traffic window.
- **Semantics drift between Browser Companion and Discover.** As `browser_ranker` and `discover_ranker` are separate families, a future shadow challenger promoted on one must not silently affect the other. *Mitigation:* the unique index `(surface_scope, model_family, slot)` in work pack PR 1 enforces isolation at the registry level; the admin API (`03_*.yaml` / `PromoteModelRequest`) requires an explicit `(surfaceScope, modelFamily)` on promote.
- **RequestId contract coordination with PR #71.** This PR requires events:batch to accept `requestId`, which extends PR #71's schema. If the two PRs merge out of order (this one first, or PR #71 hard-locks its schema before this one can amend it), events will either 400 reject valid traffic or silently drop the correlation field. *Mitigation:* have PR #71 accept `requestId` as an optional field on events from day one (no-op change); this PR flips the validation rule to required for the causally-tied subset. Contract test on PR #71 (already docs-only at `fed522a`) to be revisited when its implementation lands.
- **Event backfill starvation.** If the event-join job that backfills `clicked_entity_id` / `click_rank_active/shadow` doesn't run, promotion gates sit on `NULL` click-rank columns and either delay promotion indefinitely or green-light a challenger on incomplete evidence. *Mitigation:* per §5.3, the join job emits a counter for `events arriving with requestId but no matching observation row`; also alert when the join job's last successful run is >24 h old. Promotion-eligibility reports must explicitly show click-rank coverage percentage, not just raw observation count.

## 9. Rollout

1. Land work pack PR 1 (registry migration) on `main`.
2. Land PR #71 (Browser Companion MVP server-side) on `main` with events:batch accepting `requestId` as an **optional** field. No-op for PR #71 but removes the schema-coordination risk when this PR lands.
3. Merge this PR. Immediately: the seed migration registers LinearScorer at `(browser_sidepanel, browser_ranker, active)`; `shadow_sampling_policy` is disabled; annotate-page starts returning `recommendations[]` backed by LinearScorer; events:batch starts rejecting `view`/`click`/`dwell` events that omit `requestId` on a recognized annotate-page entityId (§4.2 contract test covers this). No shadow activity yet.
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
