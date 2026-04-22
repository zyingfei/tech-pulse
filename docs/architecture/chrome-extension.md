# Browser Companion — Server-Side Integration Design

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-22
> **Related:** [System Architecture](./system-architecture.md) · [Public GraphQL](../api/public-graphql.md) · [Internal gRPC](../api/internal-grpc.md) · bd `tech-pulse-d5e` (POC tracking)
> **Extension repo:** `techpulse-browser-companion` (external; WXT + React + TypeScript side panel; separate tracking in `tech-pulse-d5e`)
> **Scope:** This document defines the tech-pulse (server-side) integration contract for the Browser Companion. The extension itself lives in its own repo and is designed separately; fields below are the cross-repo contract both sides must honor.

## 0. Implementation Boundary (read this before writing code)

An agent is in flight against this design. To avoid scope creep while the backend lands, the content below is split across **two PRs**. This section is the contract between them — the in-flight implementer should treat the MVP list as the safe minimum and let the follow-up land separately.

### 0.1 PR #71 (MVP — lands first)

Core plugin functionality. No scorer / shadow work. Depends on nothing outside what's already on `main`.

- §3 Design Decisions **#1, #2, #3, #4, #8**
- §4.1 v0 Scope table — **all rows except "Shadow-mode readiness"**
- §5 Endpoint Contracts — all three endpoints. For `annotate-page`, the response omits `recommendations[]`, `metadata.modelVersion`, and `metadata.scorerFallback` (those ship in the follow-up).
- §5.2 server-side fan-out **steps 1, 2, 3** only. **Skip step 4** (DiscoverTechnologies) entirely for MVP.
- §6.1 REST controllers, §6.2 ExtractEntities gRPC, §6.3 GetUserHistoryByEntity gRPC, §6.5 frontend deep-link patch.
- §7 File Layout — all rows **except** the `surface_scope` / `model_family` registry seed.
- §8.1 Verification **steps 1, 2, 3, 4, 5, 6, 10**.
- §9 Risks **except** "shadow mode misrouting", "scorer failure on annotate-page", and "dependency on Active/Shadow PR 1".

The rerank feedback loop still works in MVP: events flow `/api/browser/events:batch` → `recordAnalyticsEvent` → Kafka → Redis `tp:session:{sessionId}`. Session boost applies on the same session's subsequent requests through any existing surface (`discover`, `trending_now`, etc.). No Browser-Companion-specific surface needed for that to work.

### 0.2 Follow-up PR (shadow integration — lands after the Active/Shadow work pack's PR 1)

Everything that requires the `(surface_scope, model_family, slot)` registry from `imports/active_shadow_artifacts/02_*.sql`.

- §3 Design Decisions **#5, #6, #7** (extension never chooses scorer; annotate-page fail-open on scorer failure; new `browser_sidepanel` + `browser_ranker` scope/family).
- §4.1 v0 Scope row **"Shadow-mode readiness"**.
- §5.2 fan-out **step 4** — optional, fail-open `DiscoverTechnologies` routed via `(surface='browser_sidepanel', modelFamily='browser_ranker')`, attaches `recommendations[]` + `metadata.modelVersion` + `metadata.scorerFallback` to the response.
- §6.4 Shadow Mode surface registration (taxonomy_term seeds, `model_registry_entry` row for LinearScorer at `(browser_sidepanel, browser_ranker, active)`, optional `shadow_sampling_policy` row). Hard dependency on the work pack's PR 1.
- §8.1 Verification **steps 7, 8, 9** (surface+family slot listing, scorer fail-open, silent shadow observation).
- §9 Risks "shadow mode misrouting", "scorer failure on annotate-page", "dependency on Active/Shadow PR 1".
- §10 Cross-references to the full Active/Shadow artifact bundle.

### 0.3 If PR #71 picks up follow-up scope anyway

Fine — this split is the *safe minimum*, not the maximum. If the in-flight implementation lands §5.2 step 4 or §6.4 cleanly because the work pack's PR 1 is already on the branch, keep it. The follow-up PR will just be smaller.

---

## 1. Context

The Browser Companion is a thin Chrome side-panel extension that, on explicit user action, analyzes the active tab and shows TechPulse insights (alternatives, graph relations, "you've seen this before" history, deep links into the web UI). Every user interaction flows back as an engagement signal into the existing personalized rerank.

What the server side owns:

- Three thin-client REST endpoints under `/api/browser/*` that are the **only** contract surface between the extension and tech-pulse.
- Fan-out internally to existing services (entity-catalog, graph-adjacency, streaming-signal, recommendation) so the extension never speaks GraphQL or gRPC directly.
- A new `browser_sidepanel` surface scope for Shadow Mode-aware reranking (see `imports/TechPulse_Active_Shadow_Mode_Plan`).
- One Flyway migration for a history-lookup index and one tiny frontend patch for deep-link params.

What lives in the extension repo (out of scope here, noted for completeness):

- WXT framework, React + TypeScript side panel.
- Explicit page analysis via `activeTab` + `chrome.scripting.executeScript` (triggered by side-panel open / refresh button — **no auto-scan on every page load**).
- Fixture-first sidepanel rendering, typed event queue in the service worker, privacy / page blocklist enforcement, per-host on/off.

## 2. Architecture

```
┌─ Browser Companion (separate repo: techpulse-browser-companion) ────┐
│  WXT side panel                                                     │
│    • user opens panel OR clicks refresh on a tab                    │
│    • activeTab + scripting.executeScript grabs visible text + meta  │
│    • POST /api/browser/annotate-page → rendered insights            │
│    • user interactions queued → POST /api/browser/events:batch      │
│    • GET /api/browser/config on boot + periodic refresh             │
└──────────────┬──────────────────────────────────────────────────────┘
               │ REST, thin contract
               ▼
┌─ tech-pulse gateway — /api/browser/* (new REST controllers) ────────┐
│  annotate-page  → fans out internally to:                           │
│     entity-catalog.ExtractEntities (Aho-Corasick over alias tables) │
│     graph-adjacency.GetRelatedTechnologies (relations + contrastive │
│                                              selection)             │
│     streaming-signal.GetUserHistoryByEntity (DISTINCT ON url, with  │
│                                              current-URL exclusion) │
│     recommendation.DiscoverTechnologies(surface='browser_sidepanel')│
│  events:batch   → fan-out to existing recordAnalyticsEvent path     │
│                   (Kafka user-events → Postgres user_event + Redis  │
│                    tp:session:{sessionId}) — immediate session      │
│                    boost on same session's subsequent reranks       │
│  config         → feature flags, host blocklist, flush interval     │
└─────────────────────────────────────────────────────────────────────┘
```

## 3. Design Decisions

1. **Thin contract, three endpoints.** The extension only speaks `/api/browser/*`. No direct GraphQL, no direct gRPC, no client-side taxonomy knowledge. Lets the extension stay simple and lets the server evolve annotation / ranking internally without extension releases. Aligns with the d5e POC scope.
2. **Explicit page analysis, not auto-scan.** Per d5e: `activeTab` + `scripting.executeScript` on user action. Avoids the privacy + permissions surface of a permanent content script on `<all_urls>`. Quieter on the user's browser too.
3. **Server-side NER (Aho-Corasick).** Same reasoning as prior draft: no alias bundle baked into the extension, no client-side trie, matching semantics kept consistent with the offline pipeline (`pipeline/src/extract_comention_edges.py:131–324`).
4. **Identity is device-level.** `visitorId` / `sessionId` live in extension `chrome.storage.local` and are sent on every `/api/browser/*` call. Persistence is scoped to that storage — if the user clears extension state or reinstalls, a new `visitorId` is minted and prior history is no longer reachable. Cross-device / durable identity requires auth; deferred.
5. **Extension never chooses a scorer.** Per the Active/Shadow artifact bundle (see §10): the Browser Companion surface uses the *active* scorer only. The extension never sets `scorer` / `includeShadow` / explicit `model_id`. The server resolves its scorer by `(surface_scope='browser_sidepanel', model_family='browser_ranker', slot='active')`. Silent shadow is enabled server-side by flipping `shadow_sampling_policy.enabled=true` for that `(surface, family)` pair (default `sample_rate=0.05`); developer compare is a separate debug render mode, not production shadow, and is never exposed to normal users.
6. **Scorer failure never fails the annotate-page response.** `DiscoverTechnologies` is the *only* optional step in `annotate-page`'s fan-out (step 4 in §5.2). If the active scorer load fails or throws, the endpoint still returns entities/alternatives/contrastive-relation/seen-before — `recommendations` degrades to an empty list with `metadata.scorerFallback=true`. Shadow scoring failures never affect the user-visible response either; they're logged to `shadow_eval_observation` with `error_json` set.
7. **New surface scope + model family.** `browser_sidepanel` (surface) and `browser_ranker` (model family) are registered in the control plane so slot resolution can target the Browser Companion independently of `discover` / `trending_now` / `related` / `search`. Keeps promotion + shadow eval scoped per surface.
8. **No auth layer for MVP.** `/api/browser/*` is public. CORS accepts `chrome-extension://*` origins. Same posture as the rest of the read surface.

## 4. Scope

### 4.1 v0 (this design — server side)

| Feature | What ships on the server |
|---------|-------------------------|
| Page annotation | `POST /api/browser/annotate-page` — returns detected entities with char ranges, per-entity alternatives (top 3 `alternative_to`), per-entity contrastive relation, per-entity "seen before" history |
| Contrastive relation | Picked server-side: among each entity's edges, return the highest-strength edge whose `relationType` is not already present on this page's `R_page` set; fallback to highest strength overall when all four relation types are already present |
| Seen-before | Dedup by URL, exclude the current URL, cap at 3 per entity — returned inline in annotate-page |
| Event intake | `POST /api/browser/events:batch` — fans out to existing `recordAnalyticsEvent`/Kafka path so Redis session boost and nightly LightGBM retrain pick up signal unchanged |
| Config / feature flags | `GET /api/browser/config` — returns host blocklist, event flush interval, API version, feature flags (e.g. `enableRecommendations`) |
| Shadow-mode readiness | `browser_sidepanel` registered as a `surface_scope` taxonomy term; annotate-page's internal `DiscoverTechnologies` call sends `surface="browser_sidepanel"` |
| Deep link | Frontend patch on `/?q=<name>&mode=<search|discover|trending|compare>` (unchanged from prior iteration) |

### 4.2 v1 (explicit non-goals for v0)

- Silent shadow enabled on browser_sidepanel traffic (add once the `surface_scope` slot assignment is in production).
- Durable cross-device identity (requires auth).
- `/api/browser/annotate-page` streaming response (SSE) for long pages.
- Developer compare mode surfaced through `/api/browser/*` (stays behind server-side dev flag).
- Per-user preference embeddings computed from extension events.
- Aggregate admin dashboard for `source='extension'` events.

## 5. Endpoint Contracts

### 5.1 `GET /api/browser/config`

**Purpose:** Extension pulls this on boot and then every N minutes (server-controlled interval). Lets the server change behavior without an extension release.

**Response:**
```json
{
  "apiVersion": "v1",
  "eventFlushIntervalMs": 5000,
  "maxPageBytes": 200000,
  "hostBlocklist": ["*.gov", "*.bank"],
  "featureFlags": {
    "enableRecommendations": true,
    "enableSeenBefore": true
  },
  "refreshAfterSeconds": 3600
}
```

### 5.2 `POST /api/browser/annotate-page`

**Purpose:** One call per explicit user action. Takes the active tab's URL + title + text, returns everything the side panel needs to render in a single roundtrip.

**Request:**
```json
{
  "url": "https://news.ycombinator.com/item?id=12345",
  "title": "Ask HN: Which database for ...",
  "text": "<up to 200 KB of visible page text>",
  "visitorId": "<UUID, persistent>",
  "sessionId": "<UUID, 30-min>"
}
```

**Response:**
```json
{
  "schemaVersion": "v1",
  "entities": [
    {
      "entityId": "postgres",
      "canonicalName": "PostgreSQL",
      "matchedAlias": "Postgres",
      "charStart": 431,
      "charEnd": 439,
      "confidence": 0.93,
      "alternatives": [
        {"entityId": "mysql", "canonicalName": "MySQL", "strength": 0.82},
        {"entityId": "sqlite", "canonicalName": "SQLite", "strength": 0.71},
        {"entityId": "cockroachdb", "canonicalName": "CockroachDB", "strength": 0.64}
      ],
      "contrastiveRelation": {
        "relationType": "used_with",
        "target": {"entityId": "prometheus", "canonicalName": "Prometheus"},
        "strength": 0.77,
        "rationale": "not already mentioned on this page"
      },
      "seenBefore": [
        {"url": "https://example.com/postgres-article", "title": "...", "occurredAt": "2026-04-20T10:12:00Z"}
      ]
    }
  ],
  "recommendations": [
    {"entityId": "timescaledb", "canonicalName": "TimescaleDB", "score": 0.88, "reasonCodes": ["semantic_match"]}
  ],
  "metadata": {
    "requestId": "uuid",
    "generatedAt": "2026-04-22T13:00:00Z",
    "scorerSurface": "browser_sidepanel",
    "modelVersion": "baseline-linear-v1"
  }
}
```

**Server-side fan-out:**

1. `ExtractEntities(text)` — Aho-Corasick over `technology_alias` + `technology` (new gRPC on `entity-catalog`; boot-time automaton build; word-boundary filtered; ranked by alias specificity).
2. For each matched entity, `GetRelatedTechnologies(entityId, first=20)` — compute `R_page = { relationType : ∃ edge(A,B) where A,B ∈ matched_entities }`; pick top-3 `alternative_to` and one contrastive relation whose type ∉ R_page (fallback: highest strength when R_page covers all types).
3. For each matched entity, `GetUserHistoryByEntity(visitorId, entityId, currentUrl, limit=3)` — `DISTINCT ON (url)` with `url <> :current_url` so same-page events don't collapse the list.
4. **Optional, fail-open:** `DiscoverTechnologies(entityIds=matched, surface='browser_sidepanel', modelFamily='browser_ranker', visitorId, sessionId)` — attaches ranked recommendations; the server resolves the active slot via `(surface, family, slot='active')`. The extension never sets `scorer`/`includeShadow`/`modelId`. If scorer resolution or ranking throws, the endpoint logs and returns `recommendations: []` with `metadata.scorerFallback=true` — the rest of the response (entities, alternatives, history) is unaffected. If `shadow_sampling_policy` for `(browser_sidepanel, browser_ranker)` is enabled, the server additionally runs the shadow scorer on the same candidate pool and features, and writes one row to `shadow_eval_observation`; shadow output is never returned to the extension. See `imports/active_shadow_artifacts/04_scoring_runtime_interfaces.md` §7 for the façade contract and §6 for the observation recorder.
5. Assemble response; **200 KB request body limit** (reject 413). Internal fan-out runs concurrently (virtual threads / `CompletableFuture.allOf`) against a p95 budget of 500 ms for ≤50 KB pages.

### 5.3 `POST /api/browser/events:batch`

**Purpose:** Extension queues events client-side (typed event queue in service worker) and flushes in batches. One call per flush.

**Request:**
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
      "payloadJson": "{\"url\":\"...\",\"title\":\"...\",\"annotationCount\":7,\"dwellSeconds\":42}"
    }
  ]
}
```

**Response:**
```json
{
  "accepted": 12,
  "rejected": []
}
```

**Server-side fan-out:** each event maps 1:1 to the existing `recordAnalyticsEvent` code path. `UserEventConsumer` already handles `source ∈ {mock, live}`; `extension` is forward-compatible — the field is stored as-is. Session boost in Redis (`tp:session:{sessionId}`) applies to the same session's next `discoverTechnologies` request regardless of surface. Nightly LightGBM retrain consumes the rows from `user_event` unchanged.

## 6. Backend Work

### 6.1 `/api/browser/*` REST controllers (new, on gateway)

- `GET /api/browser/config` — returns a JSON config DTO; values driven by `application.yml` / feature-flag table (admin-control) so product can tune without gateway redeploy.
- `POST /api/browser/annotate-page` — body guard: `text.length() <= 200_000` (413 on overflow); orchestrates the four-step fan-out in 5.2; returns composed response.
- `POST /api/browser/events:batch` — body guard: max 100 events per batch; maps each to the existing `recordAnalyticsEvent` path.
- CORS: extend `ServletCorsConfiguration` to accept `chrome-extension://*` for `/api/browser/*` (not only `/extract`).

### 6.2 `ExtractEntities` gRPC on entity-catalog

Unchanged from prior design: new RPC, Aho-Corasick over `technology_alias` + `technology`, normalized + word-boundary filtered, ranked by alias specificity, capped at `max_hits`. `AliasAutomatonProvider` builds on boot; rebuild on schema-version change.

### 6.3 `GetUserHistoryByEntity` gRPC on streaming-signal

- Signature: `GetUserHistoryByEntity(visitorId, entityId, currentUrl, limit)` — note `currentUrl` is part of the contract so same-visit events don't pollute the list.
- `UserEventRepository.findRecentByVisitorEntity`:
  ```sql
  SELECT DISTINCT ON (payload_json->>'url')
         payload_json->>'url'   AS url,
         payload_json->>'title' AS title,
         occurred_at
  FROM user_event
  WHERE visitor_id = :v
    AND entity_id  = :e
    AND event_type IN ('view','click','dwell')
    AND payload_json->>'url' IS NOT NULL
    AND payload_json->>'url' <> :current_url
  ORDER BY payload_json->>'url', occurred_at DESC
  LIMIT :n;
  ```
- **New migration `V17__User_Event_History_Index.sql`** (V15/V16 are taken): `CREATE INDEX ix_user_event_visitor_entity_ts ON user_event (visitor_id, entity_id, occurred_at DESC)`.

### 6.4 Shadow Mode surface registration

Depends on **PR 1 of the Active/Shadow work pack** (see `imports/active_shadow_artifacts/01_active_shadow_implementation_spec.md` §14) landing first, which introduces the registry migration — draft at `02_model_registry_and_shadow_observation.sql` — that:

- Adds `surface_scope`, `model_family`, `runtime`, `slot`, and related columns to `model_registry_entry`.
- Adds the `model_slot_transition` audit table, the `shadow_eval_observation` table, and the `shadow_sampling_policy` config table.
- Enforces `UNIQUE (surface_scope, model_family, slot WHERE slot IN ('active','shadow'))`.

On top of that migration, this design requires seeding:

- `taxonomy_term` rows for `surface_scope='browser_sidepanel'` and `model_family='browser_ranker'`.
- A `model_registry_entry` row for the LinearScorer pinned at `(surface_scope='browser_sidepanel', model_family='browser_ranker', slot='active')`. Initial ranking policy matches `discover`'s baseline; challenger ONNX models land in the `shadow` slot and graduate through the promotion gates defined in spec §11.
- An optional `shadow_sampling_policy` row for `(browser_sidepanel, browser_ranker, enabled=false, sample_rate=0.0)` — off by default until the first shadow challenger is registered.

Once those are in place, silent shadow for the Browser Companion is a control-plane toggle (`PUT /internal/admin/shadow/policy`; see `03_admin_model_control_openapi.yaml`), not a code change on the extension or the `/api/browser/*` routes. Developer compare remains behind an internal-only server flag and is never reachable from the extension.

### 6.5 Frontend deep-link params

Unchanged: `frontend/src/App.tsx:134` reads `URLSearchParams` on mount and, if `q` is present, (a) seeds `draftQuery`/`activeQuery`, (b) sets `mode` from the `mode` param when valid, (c) calls `runSearch(q)` in place of the hardcoded `runSearch(DEFAULT_QUERY)`. Just setting state isn't enough — the initial effect fires once.

## 7. File Layout (server side only)

```
services/gateway/.../rest/BrowserConfigController.java        # NEW — GET /api/browser/config
services/gateway/.../rest/BrowserAnnotateController.java      # NEW — POST /api/browser/annotate-page
services/gateway/.../rest/BrowserEventsController.java        # NEW — POST /api/browser/events:batch
services/gateway/.../rest/dto/BrowserAnnotatePage{Req,Resp}.java    # NEW — DTOs
services/gateway/.../rest/dto/BrowserEventsBatch{Req,Resp}.java     # NEW
services/gateway/.../config/ServletCorsConfiguration.java     # allow chrome-extension:// for /api/browser/*

proto/src/main/proto/techpulse/catalog.proto                  # +ExtractEntities
proto/src/main/proto/techpulse/streaming.proto                # +GetUserHistoryByEntity (with currentUrl)
services/entity-catalog/.../CatalogServiceImpl.java           # +ExtractEntities impl
services/entity-catalog/.../AliasAutomatonProvider.java       # NEW
services/entity-catalog/.../db/migration/V17__User_Event_History_Index.sql  # NEW
services/streaming-signal/.../UserEventRepository.java        # +findRecentByVisitorEntity (DISTINCT ON)
services/streaming-signal/.../StreamingSignalServiceImpl.java # +GetUserHistoryByEntity RPC

services/recommendation/.../registry/surface_scope seed       # +browser_sidepanel taxonomy term (via V2-style seed or admin API)

frontend/src/App.tsx                                          # URLSearchParams seeding on mount
```

Browser extension code (WXT, React, side panel, event queue, fixtures) lives in the external `techpulse-browser-companion` repo per `tech-pulse-d5e`. This doc does not prescribe its internals.

## 8. Verification

### 8.1 End-to-end loop on alpha

1. **Config reachability.** `curl https://<alpha>/api/browser/config` — returns the DTO.
2. **Annotate-page golden path.** `curl -X POST https://<alpha>/api/browser/annotate-page -d '{"url":"https://example.com","title":"Demo","text":"We use Postgres and Kafka with React.","visitorId":"v1","sessionId":"s1"}'` — expect hits for `postgres`, `kafka`, `react` with alternatives, contrastive relation (one per entity), empty-first-time `seenBefore`.
3. **Events batch.** `curl -X POST https://<alpha>/api/browser/events:batch -d '{"events":[{"visitorId":"v1","sessionId":"s1","eventType":"click","entityId":"postgres","occurredAt":"...","source":"extension","payloadJson":"{\"url\":\"https://example.com\",\"title\":\"Demo\"}"}]}'` — returns `{accepted:1}`.
4. **Event loop in Postgres.** `SELECT event_type, entity_id, source FROM user_event WHERE source='extension' ORDER BY received_at DESC LIMIT 10` — sees the event.
5. **Rerank influence.** Replay annotate-page against the same `sessionId` — the returned `recommendations` list has engaged entities boosted. Cross-check via `discoverTechnologies(sessionId=s1, debug: true, surface: 'browser_sidepanel')` direct GraphQL — `debug.featureValues` shows positive `session_boost`.
6. **Seen-before.** Call annotate-page twice with the same `visitorId`/`entityId` but *different* URLs — the second response's `seenBefore` lists the first URL. Same URL twice does *not* duplicate (DISTINCT ON).
7. **Surface + family scope.** Verify `taxonomy_term` has both `browser_sidepanel` (surface_scope) and `browser_ranker` (model_family); `GET /internal/admin/models/slots?surfaceScope=browser_sidepanel&modelFamily=browser_ranker` returns the LinearScorer entry in `active` and `null` (or a registered challenger) in `shadow`. The annotate-page response's `metadata.modelVersion` matches that active entry's `model_id`.
8. **Scorer fail-open.** Force a synthetic scorer failure (e.g. corrupt the active ONNX artifact in a test environment) and confirm annotate-page still returns entities + alternatives + contrastive + seen-before, with `recommendations: []` and `metadata.scorerFallback=true`. No 5xx.
9. **Silent shadow, when enabled.** With `shadow_sampling_policy(browser_sidepanel, browser_ranker, enabled=true, sample_rate=1.0)` and a registered shadow model, annotate-page responses stay byte-identical at the top level, but each sampled request produces one `shadow_eval_observation` row with non-null `active_model_id`, `shadow_model_id`, `candidate_set_hash`, rankings, and latencies.
10. **Regression — web UI.** `/?q=rust&mode=discover` still works (deep-link patch unchanged).

### 8.2 Quality gates (before smoke test)

- `./gradlew :services:entity-catalog:test :services:streaming-signal:test :services:gateway:test` passes.
- `cd pipeline && uv run pytest tests/ --ignore=tests/smoke_pipeline.py --ignore=tests/bdd -q` still green.
- `cd frontend && npm run build` passes.
- Alpha deploy via `gh workflow run non-local-integration.yml` completes green.
- Coordinate with `techpulse-browser-companion` repo to pull the new contract; their side has its own test/build gates.

## 9. Risks

- **Contract drift with extension repo.** Two repos, one contract. *Mitigation:* version the request/response under `apiVersion` in both the config endpoint and the annotate-page response; add a contract test in tech-pulse that exercises the endpoints with the extension's golden fixtures (copied into `services/gateway/src/test/resources/browser/`).
- **Annotate-page latency budget.** One round-trip replaces what could be several gRPC calls — careful orchestration. *Target:* p95 < 500 ms for ≤50 KB pages. *Mitigation:* run the four internal fan-outs concurrently (Java virtual threads or CompletableFuture.allOf), cache Aho-Corasick lookups per text hash for 60 s, bound max entities per response.
- **Event volume.** Explicit-trigger model caps events naturally (user has to open the panel), but batching still means spikes. *Mitigation:* the events-batch endpoint caps `events.length <= 100`; on burst, reject with 429 and let the extension back off.
- **Shadow mode misrouting.** If `browser_sidepanel` / `browser_ranker` aren't registered before the endpoint ships, `DiscoverTechnologies` would fall back to the `discover` slot and score the Browser Companion with the wrong model. *Mitigation:* taxonomy term seed + `model_registry_entry` row are part of the same migration; the integration test in 8.1 step 7 asserts `metadata.modelVersion` matches the active `browser_ranker` entry, not `discover_ranker`.
- **Scorer load or ranking failure on annotate-page.** Active scorer misconfiguration or ONNX runtime error must not fail the user's page annotation. *Mitigation:* design decision §3.6 — the `DiscoverTechnologies` step is wrapped in try/catch and degrades to `recommendations: []` with `metadata.scorerFallback=true`. Acceptance test 8.1 step 8 forces the failure and asserts graceful degradation.
- **Dependency on Active/Shadow PR 1.** This design's §6.4 requires the registry migration from `imports/active_shadow_artifacts/02_*.sql` (the work pack's PR 1) to land first. If this PR ships first, the `model_registry_entry` inserts for `browser_ranker` would fail. *Mitigation:* explicit ordering in the rollout plan; do not merge §6.4 seed + admin-control before the registry migration is on alpha.
- **CORS / origin spoofing.** Any client can claim `chrome-extension://*`. *Mitigation:* acceptable for v0 (read-only + append-only semantics, no PII); if abuse shows up, gate behind a per-extension-id signing header.
- **Aho-Corasick memory.** ~100k aliases ≈ 20 MB heap in `entity-catalog` — measure in the RPC unit test.

## 10. Cross-References

- **Browser Companion POC:** `tech-pulse-d5e` (bd) — tracks the external extension repo `techpulse-browser-companion`.
- **Active / Shadow work pack** (to be imported at `imports/active_shadow_artifacts/`, pending user commit):
  - `00_README.md` — overview, three modes, design constraints.
  - `01_active_shadow_implementation_spec.md` — full implementation spec; §4 (scoped resolution), §8 (Browser Companion semantics), §11 (promotion gates), §14 (PR sequence).
  - `02_model_registry_and_shadow_observation.sql` — draft migration this design depends on.
  - `03_admin_model_control_openapi.yaml` — internal control API for register/promote/archive/slots/shadow-policy — the toggle path for silent shadow on `browser_sidepanel`.
  - `04_scoring_runtime_interfaces.md` — Java runtime interfaces; §7 is the browser façade contract mirrored here.
  - `06_acceptance_tests.md` — §5 locks down Browser Companion gates this design implements.
- **Earlier Shadow plan** (superseded by the work pack above): `TechPulse_Active_Shadow_Mode_Plan.docx`.
- **Flyway version coordination:** existing migrations go through V16; this design claims V17 for the user-event history index. The registry migration from the work pack's PR 1 will claim its own version on the `entity-catalog` stream (coordinate before both land).
