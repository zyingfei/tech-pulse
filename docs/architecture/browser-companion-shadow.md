# Browser Companion — Active/Shadow Integration Design

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-22
> **Related:** [System Architecture](./system-architecture.md) · merged browser facade backend (#76, `c6628d3`) · merged Browser Companion extension (#74) · bd `tech-pulse-d5e`
> **Depends on:**
> 1. **Merged browser facade baseline on `main`** — the `BrowserFacadeController` / `BrowserAnnotationResponse` / `BrowserEventsBatchRequest` surface landed by #76 (`c6628d3`) and the sidepanel extension landed by #74. See §2 for exactly which code paths are treated as baseline.
> 2. Active/Shadow work pack's **PR 1** (registry migration + new tables). Work pack files: `imports/active_shadow_artifacts/*` — pending import at the repo's `imports/` convention.
> 3. **`requestId` correlation workstream** (new; introduced by this PR's implementation follow-up as a bundled three-layer change — see §4.2). Covers the gateway response, the extension echo path, and the streaming-signal ingest persistence. Without this workstream, the deterministic shadow-observation ↔ event join in §5.3 does not hold.
>
> **Scope:** This document covers only the **Active/Shadow integration layer** for the Browser Companion. The thin REST contract, NER/entity resolution, graph relations, history, events batching, and deep-link work already live in #76 and are treated here as existing infrastructure. This PR's implementation follow-up does touch the extension and streaming-signal ingest, but only for `requestId` propagation — see §4.2.

## 1. Context

The merged browser facade (#76, `c6628d3`) ships the Browser Companion's MVP backend: three REST endpoints (`/api/browser/config`, `/api/browser/annotate-page`, `/api/browser/events:batch`), entity resolution via catalog search + alias lookup, graph-relation / bridge / memory-recall / alternatives hydration, and `RecordUserEvent` ingest into streaming-signal. The merged extension (#74) consumes that contract via `BrowserAnnotationResponse` in `techpulse-browser-companion/src/shared/contracts/annotate.ts` and emits engagement events via `BrowserEventEnvelope` in `.../contracts/events.ts`. At that scope the Browser Companion is already useful — it annotates pages, shows alternatives/bridges/memory recall, and its engagement events feed the existing session boost and nightly retrain.

What the merged baseline deliberately does **not** ship: any Active/Shadow scoring contract around the `annotate-page` response. That's this document.

What this PR adds on top:

- A ranked `recommendations[]` list appended to the `annotate-page` response, produced by scoring the page's detected entities against an **active scorer resolved per Browser Companion surface + model family**, not by reusing `discover`'s scorer.
- A **fail-open** contract: if the scorer errors, the response still carries the existing `headStatus` / `pageEntities` / `alternatives` / `graphRelations` / `bridgeSuggestions` / `memoryRecall` / `searchLinks` fields — `recommendations[]` degrades to an empty list with `metadata.scorerFallback=true`.
- **Silent shadow** plumbing: when a shadow model is registered for `(browser_sidepanel, browser_ranker)` and `shadow_sampling_policy` is enabled, every sampled annotate-page request produces one `shadow_eval_observation` row; the user-visible response is identical to the active-only path.
- **A bundled `requestId` correlation workstream** (§4.2) that threads a server-generated `requestId` through the gateway response, the extension's event-emission path, and the streaming-signal ingest. This is a genuine three-layer change — the merged baseline has no such field in either contract today — and is load-bearing for the deterministic shadow-observation join in §5.3. It is not "no extension changes"; it is the minimum extension change this PR honestly owns.

The design follows the Active/Shadow work pack specs verbatim (see §10 Cross-References).

## 2. Prerequisites

This PR is **not mergeable** until the following are on `main`:

1. **Merged browser facade baseline (#76, `c6628d3`).** Already on `main`. Provides the code paths this PR layers on top of:
   - `services/gateway/src/main/java/com/techpulse/gateway/rest/BrowserFacadeController.java` — `/api/browser/{config,annotate-page,events:batch}` routes.
   - `services/gateway/src/main/java/com/techpulse/gateway/browser/BrowserFacadeService.java` — the annotate-page fan-out (catalog search + alias resolve + batch entities + related/bridge/memory/alternatives hydration + event publish to streaming-signal via `RecordUserEvent`).
   - `services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserAnnotationResponse.java` — the response DTO this PR extends. On-main shape: `{ headStatus, pageEntities, alternatives, graphRelations, bridgeSuggestions, memoryRecall, searchLinks }`. No `requestId` field today.
   - `services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserEventsBatchRequest.java` — the events batch DTO. On-main envelope: `{ eventId, type, occurredAt, visitorId, sessionId, tabSessionId, tabId, pageUrl, payload }`. No `requestId` field today.
   - `ServletCorsConfiguration` with `chrome-extension://*` on `/api/browser/*`.
   - **Pinned baseline:** commit `c6628d3` on `main`. If these files diverge before this PR merges, rebase + re-verify §4.1 (response additivity) and §4.2 (events envelope additivity) before merging. Contract test in this PR's implementation must assert that the on-main shape is a strict subset of the shape declared in §4.1 here — no field renames, no type changes, no semantic drift on existing fields.
2. **Merged Browser Companion extension baseline (#74).** Already on `main`. The relevant extension surfaces this PR's implementation follow-up will touch (for the §4.2 `requestId` echo path):
   - `techpulse-browser-companion/src/shared/contracts/annotate.ts` — TS type mirror of `BrowserAnnotationResponse`.
   - `techpulse-browser-companion/src/shared/contracts/events.ts` — TS type mirror of `BrowserEventEnvelope` (plus the extended `BrowserEventEnvelopeBase`).
   - `techpulse-browser-companion/entrypoints/sidepanel/App.tsx` — session context (currently stores `tabId`, `tabSessionId`, `pageUrl`; needs to also store `requestId`).
   - `techpulse-browser-companion/src/background/tabAnalysisCoordinator.ts` and `src/background/backendClient.ts` — response plumbing that carries `requestId` from backend to sidepanel state.
3. **Active/Shadow work pack — PR 1 (Registry migration and DAO).** Not yet on `main`. Provides:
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
4. **Scorer failure never fails the user request — end-to-end fail-open, not just at ranking.** Per work pack spec §13 and runtime-interfaces §4: if *any* step in the recommendation fan-out throws or times out — candidate generation, feature hydration, scorer resolution, active ranking, or the shadow sub-path — the `annotate-page` endpoint still returns all on-main response fields (`pageEntities` / `alternatives` / `graphRelations` / `bridgeSuggestions` / `memoryRecall` / `searchLinks`), with `recommendations: []` and `metadata.scorerFallback=true`. **The canonical degradation signal is `headStatus="partial"` via the existing `determineHeadStatus(recommendationDegraded=true)` path on `BrowserFacadeService` (already shipped in #76).** `metadata.scorerFallback=true` is *additional* structured detail — it never replaces or contradicts `headStatus`. The extension already renders a muted "Partial results returned" banner in that state and keeps all cards rendered; no UX change needed. See §4.3 for the precise pseudocode boundary. Shadow failures are additionally logged to `shadow_eval_observation.error_json`.
5. **Same pool, same features, different scorers.** Per work pack spec §6: candidate generation and feature hydration run once per request. Active and shadow both score the identical `CandidateSet` + `FeatureMap`. Cross-observation comparison validity requires matching `(candidate_set_hash, feature_schema_hash, policy_version, surface_scope, model_family)` — all persisted as separate columns on `shadow_eval_observation` per `02_*.sql`. Grouping or aggregating shadow observations by `candidate_set_hash` alone is unsafe; downstream analysis must filter the full tuple. See §5.3.

## 4. Contract Additions

### 4.1 Response additions (merged #76 shape stays; these fields are appended)

The on-main `BrowserAnnotationResponse` is preserved verbatim. This PR appends two new top-level fields: `recommendations` and `metadata`.

```json
{
  "headStatus": "ok",
  "pageEntities":       [ /* unchanged from #76 */ ],
  "alternatives":       [ /* unchanged from #76 */ ],
  "graphRelations":     [ /* unchanged from #76 */ ],
  "bridgeSuggestions":  [ /* unchanged from #76 */ ],
  "memoryRecall":       [ /* unchanged from #76 */ ],
  "searchLinks":        [ /* unchanged from #76 */ ],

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

- `recommendations[]` — up to N (default 10) active-scorer-ranked entities seeded by the `pageEntities` detected on the page; ordered by score desc. Empty array when `scorerFallback=true`.
- `metadata.requestId` — server-generated UUID per annotate-page response. The extension persists it in sidepanel session state and echoes it back on events originating from the panel (see §4.2). Load-bearing for the deterministic shadow-observation ↔ event join in §5.3. Not optional — every annotate-page response returns one, regardless of whether shadow is sampled for that request.
- `metadata.surfaceScope` / `metadata.modelFamily` — fixed strings for Browser Companion requests; always `"browser_sidepanel"` / `"browser_ranker"`.
- `metadata.modelVersion` — the `model_id` of the active slot that actually scored. Reflects runtime resolution, not config intent.
- `metadata.scorerFallback` — `true` when the scorer failed and the response degraded; `false` when scoring succeeded. Always paired with `headStatus="partial"` when `true` — that's the canonical degradation signal for clients. `metadata.scorerFallback` is additional structured detail (tells you *why* the response is partial — scorer, not entity detection or relations). The extension's existing "Partial results returned" banner (rendered on `headStatus==="partial"`) is the MVP UX; `metadata.scorerFallback` is not a required render surface.

Note on `schemaVersion`: the merged response has no envelope version today. This PR does not introduce one — the additive-only discipline here plus the strict-superset contract test at the pinned baseline (§7.1) is the versioning mechanism. If a future breaking change is needed, introduce the envelope at that point, not speculatively here.

### 4.2 `requestId` correlation — three-layer workstream

Silent shadow evaluation is only useful if the engagement event that follows an annotate-page response can be joined back to the `(active_model_id, shadow_model_id, candidate_set)` that produced it. The merged baseline has no such correlation field on either side of the contract — neither `BrowserAnnotationResponse` nor `BrowserEventEnvelope` carries one — which means absent this workstream, `clicked_entity_id` / `click_rank_active` / `click_rank_shadow` in `shadow_eval_observation` are mostly null in practice, and the promotion-gate data is corrupted.

This PR therefore owns a bundled three-layer `requestId` workstream. It is not "no extension changes." It is the minimum viable three-layer change required to honor the deterministic join that §5.3 depends on:

**Layer 1 — Gateway response (Java).** `BrowserAnnotationResponse` gains `metadata.requestId` (per §4.1). `BrowserFacadeService.annotatePage` generates a fresh UUID per call, stamps it into the response, and passes it to the shadow-observation recorder as the row's `request_id`.

**Layer 2 — Extension (TS).** Bundled extension-repo change: mirror the new field on `BrowserAnnotationResponse` in `src/shared/contracts/annotate.ts`, add `requestId` to `BrowserEventEnvelopeBase` in `src/shared/contracts/events.ts`, extend sidepanel session state in `entrypoints/sidepanel/App.tsx` to store `requestId` alongside `tabId` / `tabSessionId` / `pageUrl`, and have `tabAnalysisCoordinator.ts` / `backendClient.ts` thread it from response into session state. Relevant event emitters (`mapCardImpressionEvent`, `mapCardClickEvent`, bridge/memory/search-link click handlers, dismiss, dwell) attach the currently-held `requestId`. Extension-internal events with no causal tie to an annotate-page response (settings changes, future chrome-native events) leave `requestId` unset.

**Layer 3 — Batch ingest (Java + streaming-signal).** Two coordinated changes:

- `BrowserEventEnvelope` in `BrowserEventsBatchRequest` gains `requestId: String` (nullable). `BrowserFacadeService.ingestEvents` propagates it into `RecordUserEventRequest` / `UserEventEnvelope`. `streaming-signal`'s `UserEventConsumer` persists it to a new `user_event.request_id TEXT` column with an index suitable for the event-join backfill.
- **`BrowserEventsBatchResponse` DTO is upgraded** from `record BrowserEventsBatchResponse(int accepted, List<String> rejected)` to `record BrowserEventsBatchResponse(int accepted, List<RejectedEvent> rejected)` where `RejectedEvent(String eventId, String reason)`. Today the `rejected` slot is always empty on main (`BrowserFacadeService.ingestEvents` never populates it), so there is no in-flight client that depends on the old shape — but the extension's TS mirror ships the new shape in lockstep (Layer 2). Reason codes are machine-readable strings (`requestId_required`, future: `missing_visitor_id`, etc.); keep them stable and documented here as they accrete.

The events envelope post-change, using the actual field names on `main` (not the PR-#71-era names the prior draft of this doc used):

```json
{
  "events": [
    {
      "eventId": "<client-generated UUID>",
      "type": "card_click",
      "occurredAt": "2026-04-22T13:00:00Z",
      "visitorId": "<UUID>",
      "sessionId": "<UUID>",
      "tabSessionId": "<UUID>",
      "tabId": 42,
      "pageUrl": "https://...",
      "requestId": "<uuid from annotate-page response.metadata.requestId>",
      "payload": { /* per-type payload, unchanged */ }
    }
  ]
}
```

Validation rules:

- `requestId` is **required** for event `type`s that are causally tied to a specific annotate-page response — today's extended set: `card_impression`, `card_click`, `bridge_suggestion_click`, `memory_recall_impression`, `memory_recall_click`, `search_link_click`, `dismiss_card`, `page_dwell_10s`, `page_dwell_30s`, `page_dwell_60s`. For event types outside that set (e.g. a future extension-settings event) it MAY be omitted.
- Contract test: POST `/api/browser/events:batch` with a `card_click` event whose `requestId` is absent → the `rejected` array in the upgraded `BrowserEventsBatchResponse` contains `RejectedEvent(eventId=<env.eventId()>, reason="requestId_required")`, and no row is written to `user_event`. The merged controller already returns `{accepted, rejected}`; this slots into the existing rejection path — the DTO upgrade just makes rejected entries machine-readable rather than opaque strings (see Layer 3). Do not force 400-for-batch semantics; per-event rejection keeps partial batches useful.
- Join key: `user_event.request_id = shadow_eval_observation.request_id`. Deterministic; no best-effort reconciliation, no time-window heuristic.

Rollout coordination: because the baseline does not already accept this field, the implementation follow-up PR must land all three layers in lockstep (or roll out in the order described in §9). A backend-only roll-forward without the extension echo produces no shadow join data; an extension-only roll-forward without the backend ingest column silently discards the field.

### 4.3 Scorer integration — reuse of the existing `fetchRecommendations` path (not a second call)

**The merged `BrowserFacadeService.annotatePage` already invokes the recommendation service.** Its `fetchRecommendations(...)` method (`BrowserFacadeService.java:327–374`) calls `grpcClients.getRecommendationServiceStub().discoverTechnologies(DiscoverTechnologiesRequest)` and consumes scored `Recommendation` objects — including `recommendation.getScore()` (line 471) and `recommendation.getReasonRefs(0).getKey()` (line 469). Today that scored output flows *only* into `toBridgeSuggestions(...)` (line 109) and nowhere else.

This PR does **not** add a second call. The integration is in two halves:

**Recommendation-service half (behavioural, internal).** The recommendation service's existing `DiscoverTechnologies` handler learns to honor `(surface_scope, model_family, slot=active)` when the inbound request carries `surface = "browser_sidepanel"` (which `BrowserFacadeService` already passes, line ≈343). Scorer resolution happens inside the recommendation service via the `ScorerFactory` interface from `04_scoring_runtime_interfaces.md` §3. When `shadow_sampling_policy(browser_sidepanel, browser_ranker)` is enabled for this request, the service's ranking orchestrator additionally resolves the shadow scorer, ranks the same `CandidateSet`/`FeatureMap` with it, and writes a `shadow_eval_observation` row. None of that touches the gateway or the proto contract — `DiscoverTechnologiesRequest` already accepts `surface` and has no scorer parameter (confirmed against main), and it doesn't need one.

**Gateway half (surface-only).** `BrowserFacadeService.annotatePage()` makes three small changes:

1. Generate `requestId = UUID.randomUUID()` once per call, before `fetchRecommendations(...)`, and thread it through. Pass it into the recommendation-service call context (for observation-row correlation) and stamp it onto the response.
2. Surface the already-scored output. Currently `fetchRecommendations(...)` returns a `RecommendationResult` whose `recommendationResponse()` only feeds `toBridgeSuggestions(...)`. Add a mapping step that also projects each `Recommendation { entityId, canonicalName, score, reasonCodes }` into a `BrowserAnnotationResponse.Recommendation` and appends the top-N as `recommendations[]`.
3. Stamp `metadata`. `modelVersion` comes from the recommendation response (the service must surface the active slot's `model_id` on its response — coordinate with work pack PR 2). `scorerFallback` reflects the existing `recommendationDegraded` boolean that `fetchRecommendations` already returns on exception (line 372). `headStatus` comes from the existing `determineHeadStatus(snapshot, pageEntities, relatedDegraded, recommendationDegraded)` call (lines 656–680) — **no changes to `determineHeadStatus` logic**. On scorer fallback, `recommendationDegraded=true` → `headStatus="partial"` as today.

```
// Pseudocode — gateway side only. Recommendation-service internals in 04_*.md §4.
requestId = UUID.randomUUID()

// Merged baseline call. Internally resolves (browser_sidepanel, browser_ranker,
// active) when browsing surface is set; records shadow observation if sampled.
RecommendationResult rec = fetchRecommendations(request, requestId, ...)
// rec.recommendationResponse()  — existing: feeds toBridgeSuggestions(...)
// rec.recommendationDegraded()  — existing: true when the call failed
// rec.activeModelVersion()      — NEW: populated from the recommendation
//                                 service's resolved active slot model_id

recommendations = rec.recommendationDegraded()
  ? List.of()
  : project(rec.recommendationResponse(), topN = 10)
scorerFallback = rec.recommendationDegraded()

headStatus = determineHeadStatus(  // unchanged from main
  snapshot, pageEntities, relatedDegraded, rec.recommendationDegraded())

response.metadata = Metadata(
    requestId,
    generatedAt  = OffsetDateTime.now(),
    surfaceScope = "browser_sidepanel",
    modelFamily  = "browser_ranker",
    modelVersion = rec.activeModelVersion(),  // null on fallback
    scorerFallback = scorerFallback)
response.recommendations = recommendations
response.headStatus      = headStatus
// Shadow output is NEVER attached to the response body.
// requestId is always returned — even on scorerFallback=true — so events
// emitted from this panel still carry a usable correlation key.
```

Fail-open boundary — the existing `fetchRecommendations(...)` path on main already catches exceptions and returns `recommendationDegraded=true` (line 372). The only additions here are (a) extending that catch to cover the new scorer-resolution / shadow-orchestration code paths inside the recommendation service (not the gateway), and (b) populating `metadata.scorerFallback` from the same degraded flag the gateway already reads. A transient recommendation-path dependency failure never turns an annotate-page request into a 5xx — that's true on main today for the non-scorer degradation, and stays true for the scorer case.

Invariants (all enforced inside the recommendation service's orchestrator, not the gateway):

- Same `CandidateSet` AND same `FeatureMap` drive both the active and shadow scoring — the load-bearing invariant of shadow eval. Because candidate generation and feature hydration happen once per `DiscoverTechnologies` call, and the orchestrator passes the same in-memory objects to both `rank(active, ...)` and `rank(shadow, ...)`, this falls out naturally from single-call reuse. The orchestrator unit test asserts both calls receive identical pointers.
- Shadow failures never propagate. Recorded to `shadow_eval_observation.error_json`; active result returns normally.
- Active scorer resolution can itself fall back to `LinearScorer` when an ONNX artifact is missing or the feature schema hash doesn't match runtime. That inner fallback is transparent at the contract boundary (reflected only in `metadata.modelVersion`); the outer `scorerFallback=true` flag is reserved for *unrecoverable* failures where the active path couldn't produce *any* ranked output.
- Bounded timeouts: the recommendation service's `DiscoverTechnologies` handler bounds active work at `T_rec` (default 300 ms) and shadow at `shadow_sampling_policy.max_extra_latency_ms`. Exceeding either is treated the same as an exception: degrade-or-record-failure per above.

## 5. Backend Work

### 5.1 Seed `browser_sidepanel` + `browser_ranker`

- `taxonomy_term` inserts for `surface_scope='browser_sidepanel'` and `model_family='browser_ranker'`. Delivered as:
  - A new Flyway migration on the `entity-catalog` stream if the work pack's registry migration is already on main, OR
  - An admin-control bootstrap call at service startup if the work pack prefers runtime seeding.
- `model_registry_entry` row: register LinearScorer at `(surface_scope='browser_sidepanel', model_family='browser_ranker', slot='active', runtime='linear')`, reusing the existing LinearScorer artifact. Feature schema hash matches the currently-active `discover` LinearScorer's hash.
- `shadow_sampling_policy` row: `(surface='browser_sidepanel', family='browser_ranker', enabled=false, sample_rate=0.0)`. Off until a shadow challenger is registered and validated.

### 5.2 Extend the existing `fetchRecommendations` path (no new gateway call)

The gateway does not gain a new fan-out step. It extends what's already happening:

- **Recommendation service (the real behavioural change).** The existing `DiscoverTechnologies` handler gains surface-aware scorer resolution. When the inbound request has `surface="browser_sidepanel"`, it resolves `(surface_scope="browser_sidepanel", model_family="browser_ranker", slot="active")` through `ScorerFactory` (`04_scoring_runtime_interfaces.md` §3). Its ranking orchestrator wraps the active scoring in a shadow-sampled rank-twice path (`04_*.md` §4) — same `CandidateSet` and `FeatureMap` passed to both scorers, observation row written via `ShadowObservationRecorder`. None of this is visible on the proto boundary today; `DiscoverTechnologiesRequest.surface` already carries enough info.
- **Recommendation-service response envelope.** Add `activeModelVersion` (the resolved slot's `model_id`) to whatever `DiscoverTechnologiesResponse` returns today (or an adjacent metadata blob), so the gateway can stamp `metadata.modelVersion`. Coordinate with work pack PR 2/3 — may already exist in the spec.
- **Gateway (surface-only).** `BrowserFacadeService.annotatePage()` generates `requestId` per call, passes it into `fetchRecommendations(..., requestId, ...)`, and uses the returned `RecommendationResult` both for its existing `toBridgeSuggestions(...)` flow *and* for a new projection into `recommendations[]`. `metadata` is stamped from the result's degraded flag + `activeModelVersion`. `headStatus` comes from the unchanged `determineHeadStatus` call. `BrowserFacadeController` itself stays thin — no new endpoints.
- **`ScorerFactory` dependency.** If that interface doesn't exist yet in tech-pulse, the work pack's PR 3 introduces it; this PR's recommendation-service changes depend on that landing first (or coordinate in-flight).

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
# Recommendation service — scorer interfaces and shadow plumbing
services/recommendation/.../scoring/ScorerFactory.java                      # interface per 04_*.md §3 (coordinate with work pack PR 3)
services/recommendation/.../scoring/LinearScorer.java                       # existing — re-registered under (browser_sidepanel, browser_ranker, active)
services/recommendation/.../scoring/RankingOrchestrator.java                # extends existing orchestrator with shadow-wrap try/catch per 04_*.md §4
services/recommendation/.../shadow/ShadowObservationRecorder.java           # NEW interface impl
services/recommendation/.../shadow/ShadowSamplingPolicyProvider.java        # NEW — deterministic per-request sampling

# Gateway — browser facade extensions (real class names on main after #76)
services/gateway/src/main/java/com/techpulse/gateway/browser/BrowserFacadeService.java
                                                                             # +requestId generation per call; +project existing fetchRecommendations
                                                                             #  output into recommendations[]; +metadata stamping; headStatus via
                                                                             #  existing determineHeadStatus (no change to that function)
services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserAnnotationResponse.java
                                                                             # +recommendations, +metadata (requestId, generatedAt, surfaceScope,
                                                                             #  modelFamily, modelVersion, scorerFallback)
services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserEventsBatchRequest.java
                                                                             # +requestId on BrowserEventEnvelope (nullable);
                                                                             # validation: requestId required for causally-tied event types (§4.2)
services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserEventsBatchResponse.java
                                                                             # UPGRADE: rejected : List<String> → List<RejectedEvent{eventId, reason}>;
                                                                             # ingestEvents populates rejected on validation failure (§4.2 Layer 3)

# Entity-catalog — registry + policy seeds (coordinate with work pack PR 1)
services/entity-catalog/.../db/migration/V??__Seed_Browser_Sidepanel.sql    # NEW — taxonomy_term + model_registry_entry + shadow_sampling_policy seeds

# Streaming-signal — user_event.request_id column + propagation
services/streaming-signal/.../db/migration/V??__User_Event_RequestId.sql    # NEW — ALTER TABLE user_event ADD COLUMN request_id TEXT + index (request_id)
services/streaming-signal/.../UserEventConsumer.java                        # +persist UserEventEnvelope.requestId → user_event.request_id

# Extension repo (techpulse-browser-companion, zyingfei/techpulse-browser-companion)
src/shared/contracts/annotate.ts                                            # +metadata on BrowserAnnotationResponse
src/shared/contracts/events.ts                                              # +requestId on BrowserEventEnvelopeBase (nullable);
                                                                             # +upgraded BrowserEventsBatchResponse.rejected mirror:
                                                                             #   { eventId: string, reason: string }[]
entrypoints/sidepanel/App.tsx                                               # +persist requestId in session context alongside tabId/tabSessionId/pageUrl
src/background/backendClient.ts                                             # +surface metadata.requestId back through ANALYZE_ACTIVE_PAGE result;
                                                                             # +log structured rejected[] entries (dev builds) for observability
src/background/tabAnalysisCoordinator.ts                                    # +thread requestId into session state
src/sidepanel/state/panelState.ts (mapCardClickEvent / mapCardImpressionEvent
 and siblings)                                                              # +attach requestId on causally-tied events

imports/active_shadow_artifacts/                                            # [pending separate import] — cited throughout this design
```

Explicitly **not** in this PR:

- The `model_registry_entry` schema expansion itself, `shadow_eval_observation` / `shadow_sampling_policy` table creation, and the admin-control API for register/promote/archive/slots/shadow-policy. All of that is the Active/Shadow work pack's PR sequence (PR 1–4 in `01_*.md` §14).
- The core `/api/browser/*` route surface (three endpoints, request bodies, existing response fields for `headStatus` / `pageEntities` / `alternatives` / `graphRelations` / `bridgeSuggestions` / `memoryRecall` / `searchLinks`, existing events envelope fields) — all in the merged #76 baseline. This PR **adds** `recommendations[]` + `metadata` to annotate-page (§4.1) and **adds** `requestId` to the events envelope (§4.2); both are strictly additive over `c6628d3`.

## 7. Verification

### 7.1 Pre-deploy

- `./gradlew :services:recommendation:test :services:gateway:test :services:entity-catalog:test :services:streaming-signal:test` — all green.
- Contract test: feed a known page into annotate-page, assert response schema matches §4.1 (all existing fields — `headStatus` / `pageEntities` / `alternatives` / `graphRelations` / `bridgeSuggestions` / `memoryRecall` / `searchLinks` — plus the new `recommendations` and `metadata`) **and** is a strict superset of the on-main schema at the pinned baseline commit (`c6628d3`, `BrowserAnnotationResponse.java`).
- Contract test: `POST /api/browser/events:batch` with a causally-tied event (`type ∈ {card_impression, card_click, bridge_suggestion_click, memory_recall_impression, memory_recall_click, search_link_click, dismiss_card, page_dwell_10s, page_dwell_30s, page_dwell_60s}`) that omits `requestId` → the response deserializes as the upgraded `BrowserEventsBatchResponse(int accepted, List<RejectedEvent> rejected)` shape, with `rejected[0] = RejectedEvent(eventId=<env.eventId()>, reason="requestId_required")`; no row is written to `user_event` for that envelope. Non-causal event types (e.g. hypothetical `settings_changed`) without `requestId` → accepted. Include a schema-shape assertion that rejects the old `List<String>` form to catch serialization regressions.
- Unit test: `ScorerFactory.resolveSlot(browser_sidepanel, browser_ranker, ACTIVE)` returns the seeded LinearScorer entry.
- Unit test — fail-open breadth. For each synthetic failure (candidate generation throws, feature hydration throws, scorer resolution throws, active `rank(...)` throws, active times out > `T_rec`) the annotate-page response has `recommendations: []`, `metadata.scorerFallback=true`, HTTP 200. Run each failure mode as its own case; a shared "scorer failure" test is insufficient per the adversarial review.
- Unit test — orchestrator candidate/feature identity. Spy on `rank(...)` and assert active and shadow receive the same `CandidateSet` and `FeatureMap` references; a divergence fails the test loudly.
- Unit test — shadow failure is silent. Shadow scorer throws → response unchanged; `shadow_eval_observation.error_json` populated with a non-empty error message; no 5xx, no log at ERROR level on the request path.

### 7.2 On alpha

1. **Slot listing.** `curl https://<alpha>/internal/admin/models/slots?surfaceScope=browser_sidepanel&modelFamily=browser_ranker` — returns the LinearScorer entry in `active`, `null` in `shadow`.
2. **Recommendations populated.** Call `POST /api/browser/annotate-page` with a known-tech page. Response now includes `recommendations[]` with 5–10 entries and `metadata.modelVersion` matching the active LinearScorer's `model_id`. `scorerFallback=false`.
3. **Session boost survives.** Emit a few `card_click` events (each carrying `requestId` per §4.2) for one of the recommended entities via `/api/browser/events:batch` with `sessionId=X`. Replay annotate-page with the same `sessionId=X`. The boosted entity's rank in `recommendations[]` improves vs. a cold session. Cross-check `discoverTechnologies(sessionId=X, debug: true, surface: 'browser_sidepanel')` directly via GraphQL — `debug.featureValues` shows positive `session_boost`.
4. **Scorer fail-open (real).** Register a deliberately broken ONNX model into `(browser_sidepanel, browser_ranker, active)`. Call annotate-page. Response still contains `pageEntities` / `alternatives` / `graphRelations` / `bridgeSuggestions` / `memoryRecall` / `searchLinks`; `recommendations: []`, `metadata.scorerFallback=true`, `metadata.requestId` is present and well-formed, **`headStatus="partial"`** (via the existing `determineHeadStatus(recommendationDegraded=true)` path — confirm the "Partial results returned" banner renders in the extension), HTTP 200. Revert the registry change; subsequent call is healthy again (`headStatus="complete"`, `scorerFallback=false`).
4b. **Broader fail-open boundary.** Inject a candidate-provider or feature-hydrator failure inside the recommendation service (feature-flag a throw for a test visitorId) and re-verify the same outcome — annotate-page returns all on-main response fields, `recommendations: []`, `scorerFallback=true`, `headStatus="partial"`, `metadata.requestId` present, HTTP 200. This is the case the original adversarial review flagged: a narrow try/catch around `rank(...)` alone would let this path 5xx.
5. **Silent shadow, full sample.** Register a second LinearScorer (or any working model) into `(browser_sidepanel, browser_ranker, shadow)`. Toggle `shadow_sampling_policy(browser_sidepanel, browser_ranker, enabled=true, sample_rate=1.0)` via `PUT /internal/admin/shadow/policy`. Call annotate-page twice. Response bodies are byte-identical to the non-shadow path at the top level. Two rows appear in `shadow_eval_observation` with non-null `active_model_id`, `shadow_model_id`, matching `candidate_set_hash`, populated ranking arrays + latencies.
6. **Silent shadow, sampled off for a request.** Toggle `sample_rate=0.0`. Annotate-page calls produce no new `shadow_eval_observation` rows; active path unchanged.
7. **Observation join — deterministic requestId path.** After step 3, inspect `shadow_eval_observation` for the requests from step 3 — `clicked_entity_id`, `click_rank_active`, `click_rank_shadow` backfill once the event-join job runs. Cross-check: `SELECT COUNT(*) FROM user_event WHERE request_id IS NOT NULL AND type IN ('card_impression','card_click','bridge_suggestion_click','memory_recall_impression','memory_recall_click','search_link_click','dismiss_card','page_dwell_10s','page_dwell_30s','page_dwell_60s')` equals the count of causally-tied events emitted from panels opened during the test window. Any such events with `request_id IS NULL` are a contract violation that should have been in the events:batch `rejected[]` array — see §4.2.
8. **RequestId contract rejection.** Send an events:batch with a `card_click` event that omits `requestId` → the response's `rejected[]` array contains `RejectedEvent(eventId=<env.eventId()>, reason="requestId_required")` (the upgraded structured shape from §4.2 Layer 3); no row written to `user_event`. Deserialize the response as the new DTO shape to confirm the upgrade is wire-visible. Repeat with `requestId` present → event lands in `accepted`, row written with `user_event.request_id` populated.

## 8. Risks

- **Landing before work pack PR 1.** This PR cannot deploy without the expanded `model_registry_entry` schema and the new tables. *Mitigation:* CI contract test ensures presence of the `slot` column and the observation/policy tables before the gateway bean wires up — missing migration → startup failure with a clear message.
- **Scorer resolution performance.** Every annotate-page call hits the scorer resolver. On a per-request basis this is <1 ms if cached. *Mitigation:* cache resolved `ResolvedScorer` per `(surface, family, slot, feature_schema_hash)` for 30 s; invalidate on slot transitions via an admin-control event bus or periodic re-read.
- **Shadow path extending tail latency.** Even with `max_extra_latency_ms`, p99 can drift. *Mitigation:* shadow runs on a bounded virtual-thread pool separate from the active path; it cannot steal active's pool. Shadow latency is recorded per-request and visible in `admin-control/shadow/observations/summary`.
- **Candidate set drift.** If the orchestrator ever regenerates candidates inside the shadow branch (e.g. a lazy provider), shadow observations become noise. *Mitigation:* the `CandidateSet` and `FeatureMap` are passed by reference into both `rank(...)` calls; a unit test on the orchestrator asserts both calls receive identical pointers.
- **Fail-open hiding breakage.** If the scorer is *always* falling back, users lose recommendations silently and `metadata.scorerFallback` is the only signal. *Mitigation:* gateway emits a counter `browser.annotate.scorer_fallback` to Prometheus; alert at >5% over 15 min on any `browser_sidepanel` traffic window.
- **Semantics drift between Browser Companion and Discover.** As `browser_ranker` and `discover_ranker` are separate families, a future shadow challenger promoted on one must not silently affect the other. *Mitigation:* the unique index `(surface_scope, model_family, slot)` in work pack PR 1 enforces isolation at the registry level; the admin API (`03_*.yaml` / `PromoteModelRequest`) requires an explicit `(surfaceScope, modelFamily)` on promote.
- **Three-layer `requestId` rollout coordination.** The merged baseline ships without `requestId` in either the annotate-page response or the events envelope. A backend-first roll-forward (gateway returns `metadata.requestId`, extension isn't yet echoing it, ingest isn't yet persisting it) produces shadow observation rows that never get joined — promotion gates starve on null click-ranks. An extension-first roll-forward (extension starts echoing a field the gateway doesn't yet return) attaches `undefined` on events, which the ingest layer silently drops. *Mitigation:* all three layers (gateway response, extension echo, ingest column + rejection rule) ship together as a single implementation-PR set, in the order specified in §9. Feature flag on the ingest-side `requestId_required` validator so the gateway can flip enforcement *after* the extension rollout has been verified to populate the field end-to-end.
- **`BrowserEventsBatchResponse` DTO upgrade is a wire-visible breaking change.** `rejected: List<String>` → `rejected: List<RejectedEvent{eventId, reason}>`. Today the `rejected` slot is always empty on main (`BrowserFacadeService.ingestEvents` never populates it — confirmed at `BrowserFacadeService.java:168`), so there is no in-flight client decoding opaque strings out of it. The upgrade is still *technically* a breaking contract change: any future or external deserializer that treated `rejected[i]` as a string will break. *Mitigation:* (a) ship the extension TS mirror in the same implementation PR set — the extension is the only live consumer we know of; (b) document the new `reason` codes (starting with `requestId_required`) in the design doc and keep them append-only; (c) contract test in §7.1 asserts the response deserializes as the new shape so we catch regressions early.
- **Event backfill starvation.** If the event-join job that backfills `clicked_entity_id` / `click_rank_active/shadow` doesn't run, promotion gates sit on `NULL` click-rank columns and either delay promotion indefinitely or green-light a challenger on incomplete evidence. *Mitigation:* per §5.3, the join job emits a counter for `events arriving with requestId but no matching observation row`; also alert when the join job's last successful run is >24 h old. Promotion-eligibility reports must explicitly show click-rank coverage percentage, not just raw observation count.

## 9. Rollout

Pre-reqs (must be on `main` before step 1):

- Merged browser facade (#76, `c6628d3`) — already landed.
- Merged Browser Companion extension (#74) — already landed.
- Active/Shadow work pack PR 1 (registry migration + new tables) — not yet landed; blocker for step 1.

Ordered rollout of this PR's implementation follow-up:

1. **Gateway — backend, `requestId` emission enabled; events ingest accepts `requestId` as optional.** Merge the gateway-side slice: `BrowserFacadeService` now stamps `metadata.requestId` onto every annotate-page response; `BrowserEventEnvelope` accepts the new `requestId` field but does NOT yet reject events that omit it (`requestId_required` validator flag off). Streaming-signal migration adds `user_event.request_id` and consumer persists it. Outcome: zero user-visible change, zero dropped traffic; observation rows start accumulating with non-null `request_id`, event rows still mostly null.
2. **Extension — release a new build that reads `metadata.requestId` and echoes it on causally-tied events.** Wait for adoption across active users (or force-update, per extension distribution policy). Monitor: `SELECT COUNT(*) FILTER (WHERE request_id IS NOT NULL) / COUNT(*) FROM user_event WHERE type IN (<causal set>)` → watch it climb toward 100% as the new build rolls out.
3. **Gateway — flip `requestId_required` enforcement on.** Once step 2's coverage is ≥ 99% over a rolling 24 h window, flip the flag; events:batch now routes missing-`requestId` causally-tied events into `rejected[]`. Outcome: deterministic join preconditions now hold.
4. **Seed the browser scorer.** Seed migration registers LinearScorer at `(browser_sidepanel, browser_ranker, active)`; `shadow_sampling_policy` is disabled. Annotate-page starts returning populated `recommendations[]`. No shadow activity yet. (This step is blocked on work pack PR 1 being on `main` — hence listed after steps 1–3 so the correlation plumbing is already trustworthy when scorer-linked observations start.)
5. **Register the first ML challenger** at `(browser_sidepanel, browser_ranker, shadow)` via admin-control `POST /models/register` + `POST /models/promote` with `targetSlot=shadow`.
6. **Enable sampling:** `PUT /internal/admin/shadow/policy` with `enabled=true, sample_rate=0.05`.
7. Observe `shadow_eval_observation` for a week; evaluate divergence, latency, click-rank gap per work pack §11 promotion gates.
8. Graduate via `POST /internal/admin/models/promote` with `targetSlot=active, keepPreviousActiveAsShadow=true`. Previous LinearScorer moves to `shadow` slot for rollback safety.

## 10. Cross-References

- **Merged browser facade backend — PR #76 (`c6628d3`).** The underlying MVP this PR layers on top of. Relevant paths:
  - `services/gateway/src/main/java/com/techpulse/gateway/rest/BrowserFacadeController.java` (routes)
  - `services/gateway/src/main/java/com/techpulse/gateway/browser/BrowserFacadeService.java` (fan-out)
  - `services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserAnnotationResponse.java` (baseline response shape this PR extends)
  - `services/gateway/src/main/java/com/techpulse/gateway/rest/dto/BrowserEventsBatchRequest.java` (baseline events envelope this PR extends)
- **Merged Browser Companion extension — PR #74.** The sidepanel consumer. Relevant contract files: `techpulse-browser-companion/src/shared/contracts/annotate.ts`, `.../contracts/events.ts`. State wiring in `entrypoints/sidepanel/App.tsx`.
- **bd `tech-pulse-d5e`:** tracks the external `techpulse-browser-companion` extension repo — implementation follow-up for §4.2 layer 2 lands there.
- **Active/Shadow Recommendation Serving work pack** (pending import at `imports/active_shadow_artifacts/`):
  - `00_README.md` — three-mode summary.
  - `01_active_shadow_implementation_spec.md` — full spec; §4 scoped resolution, §6 request-time flow, §8 Browser Companion semantics, §11 promotion gates, §13 failure behavior, §14 PR sequence.
  - `02_model_registry_and_shadow_observation.sql` — the registry migration this PR depends on.
  - `03_admin_model_control_openapi.yaml` — register/promote/archive/slots/shadow-policy/observations-summary.
  - `04_scoring_runtime_interfaces.md` — Java runtime interfaces; §3 ScorerFactory, §4 RankingOrchestrator, §5 sampling, §6 observation recorder, §7 browser façade contract.
  - `06_acceptance_tests.md` — §5 Browser Companion gates enforced here.
- **Earlier Shadow plan** (superseded): `TechPulse_Active_Shadow_Mode_Plan.docx`.
