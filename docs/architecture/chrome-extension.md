# Chrome Extension — Design

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-22
> **Related:** [System Architecture](./system-architecture.md) · [Public GraphQL](../api/public-graphql.md) · [Internal gRPC](../api/internal-grpc.md)

## 1. Context

A Chrome MV3 extension that annotates tech entities on any webpage and turns every page visit into a first-class signal for the tech-pulse recommendation system. Three things the extension does:

- **Reads** the DOM of whatever page the user is on and surfaces inline badges for recognized tech.
- **Explains** via a side panel: alternatives, a contrastive graph relation, "you've seen this before" history, and a deep link into the existing UI search.
- **Writes** user engagement back via the existing `recordAnalyticsEvent` mutation, which already feeds (a) Redis session-boost at rerank time (immediate) and (b) the nightly LightGBM retrain via `user_event` (engagement labels landed in f2b55a9 / 7d46f85).

This closes the loop between "what the user actually reads out in the wild" and the personalized rerank — without asking the user to manually bookmark or paste URLs.

## 2. Architecture

```
┌─ Chrome Tab (any website) ──────────────────────────────────────┐
│  content_script                                                 │
│    • serializes visible text (TreeWalker, skip code/pre)        │
│    • POST /extract → [{entity_id, char_range, canonical_name}]  │
│    • splices hits back into DOM as <tp-badge> spans             │
│    • intersection observer → dwell timer → events               │
│  side panel (shadow DOM)                                        │
│    • per-entity card: alternatives, contrastive relation,       │
│      seen-before list (server-backed), deep-link button         │
└──────────────┬──────────────────────────────────────────────────┘
               │
       ┌───────┴────────┐
       ▼ REST           ▼ GraphQL
┌─────────────┐   ┌─────────────────────────────────────────────┐
│ /extract    │   │ /graphql on tech-pulse gateway              │
│ {url, text} │   │   getRelatedTechnologies(entityId)          │
│ → [hits]    │   │   discoverTechnologies(input)               │
│             │   │   recordAnalyticsEvent(input)               │
│             │   │   [NEW] userHistoryByEntity(entityId, k)    │
└─────────────┘   └─────────────────────────────────────────────┘
        │                           │
        ▼                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ entity-catalog gRPC (NEW: ExtractEntities)                      │
│ graph-adjacency gRPC (existing, surfaced via GraphQL)           │
│ streaming-signal gRPC (NEW: GetUserHistoryByEntity)             │
│ Postgres: technology, technology_alias, tech_adjacency,         │
│           user_event                                            │
│ Redis: tp:session:{sessionId} (session-boost, immediate)        │
└─────────────────────────────────────────────────────────────────┘
```

## 3. Design Decisions

1. **Backend target: alpha K3s (192.168.10.133).** Extension host permissions and `TECHPULSE_BASE` pin to the alpha ingress. Backend changes deploy to alpha before the extension is usable; extension dev can proceed in parallel against mocks.
2. **NER is server-only, on a dedicated REST channel** (`POST /extract`, not GraphQL). Raw page text goes to the server; no client-side alias trie, no baked alias bundle. Keeping this outside GraphQL avoids schema churn for a text-heavy, read-only call and leaves the door open for streaming responses later. Trade: ~100–300 ms roundtrip before badges render on short pages; ~500–800 ms on long-form articles.
3. **Seen-before is server-backed from day one** via a new `userHistoryByEntity(visitorId, entityId, limit)` GraphQL query. History persists across tabs and sessions on the same device for as long as `chrome.storage.local` keeps the same `visitorId`. If the user clears extension storage or reinstalls the extension, a new `visitorId` is generated and prior history is no longer reachable — cross-device / durable-identity unification requires auth, which is a v1 concern.
4. **Identity is device-level.** `visitorId` / `sessionId` live in `chrome.storage.local`, not cookies. The extension passes them explicitly on every event + discover + history call. Cross-surface identity unification (web UI cookies ↔ extension storage) is a v1 concern.
5. **No auth layer.** `/graphql` and `/extract` are public. Chrome extensions bypass CORS via MV3 host permissions; the gateway's CORS config is extended to accept `chrome-extension://*` origins for `/extract`.

## 4. Scope

### 4.1 v0 (this design)

| Feature | What ships |
|---------|-----------|
| Inline annotation | Server-side match via `POST /extract`; `<tp-badge>` inline spans |
| (a) Alternatives | Click badge → card shows top 3 `alternative_to` neighbors |
| (b) Contrastive relation | Card also shows one relation of a different type: highest-weight edge whose `relationType` is NOT already mentioned on the current page. Falls back to highest-strength edge overall when all four relation types are already present on the page |
| (c) Seen-before | `userHistoryByEntity(entityId, limit=3)` aggregates `user_event` rows for this `visitorId` where `entity_id` matches; card shows last 3 URLs + titles |
| (d) Deep link | Card button opens `<alpha>/?q=<name>&mode=search` in a new tab |
| (e) Engagement events | Badge visible → `view`; card open → `click`; panel dwell >15 s → `dwell`. All tagged `source: "extension"` |

### 4.2 v1 (explicit non-goals for v0)

- Cross-surface identity unification (mirror web UI cookies into extension storage when the active tab is on the tech-pulse domain).
- Unify extension popup UI with frontend `TechnologyCard` via a published component package.
- Streaming / SSE extraction responses for very long pages.
- Per-site on/off rules, block-list UI.
- Firefox MV3 + Safari port.
- LLM-based contextual disambiguation inside `/extract` (alias trie is sufficient for v0; LLM pass is a quality lift).
- Account-based auth.

## 5. Integration Points

### 5.1 REST (new channel, text-heavy)

| Purpose | Operation |
|---------|-----------|
| Extract entities from page text | `POST /extract` — body `{url, text}` → `[{entityId, canonicalName, matchedAlias, charStart, charEnd, confidence}]` |

### 5.2 GraphQL (existing + one new query)

| Purpose | Operation | Reference |
|---------|-----------|-----------|
| Alternatives + all graph relations | `getRelatedTechnologies(entityId, first)` | `schema.graphqls:38` — returns `relationType` per edge; client filters for (a) and picks contrastive edge for (b) |
| Rerank boosted by extension events | `discoverTechnologies(input)` | `schema.graphqls:36`; pass `visitorId` + `sessionId` (fields 142–143) |
| Event emission | `recordAnalyticsEvent(input)` | `schema.graphqls:13`; `eventType` ∈ {`search`, `click`, `view`, `dwell`} |
| Seen-before per entity | `userHistoryByEntity(visitorId, entityId, limit)` (new) → `[UserHistoryItem!]!` with `{url, title, occurredAt}` | New query + resolver |

### 5.3 Event shape the extension emits

```json
{
  "visitorId": "<extension-managed UUID>",
  "sessionId": "<extension-managed UUID, 30-min refresh>",
  "eventType": "view | click | dwell",
  "entityId": "postgres",
  "occurredAt": "2026-04-22T13:00:00Z",
  "source": "extension",
  "payloadJson": "{\"url\":\"...\",\"title\":\"...\",\"annotationCount\":7,\"dwellSeconds\":42}"
}
```

`UserEventConsumer` already handles `source ∈ {mock, live}`; `extension` is forward-compatible — the field is stored as-is. Session boost in Redis (`tp:session:{sessionId}`) applies the same session events arrive in.

## 6. Backend Work

### 6.1 `POST /extract` + `ExtractEntities` gRPC

- **Proto:** add `rpc ExtractEntities(ExtractRequest) returns (ExtractResponse)` to `catalog.proto`. Request `{text, max_hits}`, response `repeated Hit { entity_id, canonical_name, matched_alias, char_start, char_end, confidence }`.
- **Java impl in `CatalogServiceImpl`:** on boot, load `technology` + `technology_alias` into an Aho-Corasick automaton (`org.ahocorasick:ahocorasick`). On request: normalize, run automaton, filter to word-boundary matches, rank by alias specificity (longer alias → higher confidence), cap at `max_hits`. Mirror matching semantics from `pipeline/src/extract_comention_edges.py:131–324` for consistency with the offline pipeline.
- **Gateway:** new `ExtractController` at `POST /extract` with a 200 KB body guard (413 on overflow). Delegates to `entity-catalog` gRPC. Extend `ServletCorsConfiguration` to accept `chrome-extension://*` for `/extract`.

### 6.2 `userHistoryByEntity` GraphQL query

- **Schema addition:**
  ```graphql
  type UserHistoryItem { url: String!, title: String, occurredAt: String! }
  type UserHistoryResult { items: [UserHistoryItem!]!, totalCount: Int! }
  userHistoryByEntity(visitorId: String!, entityId: ID!, limit: Int = 5): UserHistoryResult
  ```
- **Resolver** delegates to a new `streaming-signal` gRPC `GetUserHistoryByEntity`. It accepts the current page URL from the caller (passed by the extension) and excludes rows whose `payload_json->>'url'` equals it — "seen before" is always other pages, not this one.
- **`UserEventRepository.findRecentByVisitorEntity`:** returns one row per distinct URL so view→click→dwell on the same visit collapses into a single history entry. Sketch:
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
- **New migration `V17__User_Event_History_Index.sql`** (V15 and V16 are already taken by `Snapshot_Signal_Table` and `Taxonomy_DependencyOf_Semantic`): `CREATE INDEX ix_user_event_visitor_entity_ts ON user_event (visitor_id, entity_id, occurred_at DESC)`.

### 6.3 Frontend deep-link params

Patch `frontend/src/App.tsx:134` (initial `useEffect`) to read `URLSearchParams` on mount and, if `q` is present, (a) seed `draftQuery` / `activeQuery` with its value, (b) set `mode` from the `mode` param when it's in `{search, discover, trending, compare}`, and (c) call `runSearch(q)` in place of the current hardcoded `runSearch(DEFAULT_QUERY)`. Just setting state is not enough — the initial effect runs once and does not re-fire on `activeQuery` changes, so without passing the URL value directly into `runSearch`, a deep link like `/?q=rust&mode=discover` would still load Kubernetes results and seed Discover from them. Default load path (no params) is unchanged: fall back to `DEFAULT_QUERY` and `mode='search'`.

## 7. File Layout

### 7.1 Extension (new)

```
extension/
├── manifest.json
├── package.json
├── vite.config.ts
├── src/
│   ├── background/service_worker.ts    # identity, network proxy
│   ├── content/
│   │   ├── content_script.ts           # orchestrates scan → extract → splice
│   │   ├── dom_text.ts                 # TreeWalker visible-text serialization
│   │   ├── badges.ts                   # splice hits back into DOM
│   │   ├── panel.ts                    # shadow-DOM side panel
│   │   └── overlay.css
│   ├── popup/{popup.html, popup.ts}    # on/off toggle, stats, link to UI
│   └── shared/
│       ├── api.ts                      # fetch wrappers for /extract and /graphql
│       ├── identity.ts                 # visitorId/sessionId in chrome.storage
│       └── events.ts                   # debounced event queue
└── tests/                              # unit tests for shared + content modules
```

### 7.2 Backend

```
proto/src/main/proto/techpulse/catalog.proto                         # +ExtractEntities
proto/src/main/proto/techpulse/streaming.proto                       # +GetUserHistoryByEntity
services/entity-catalog/.../CatalogServiceImpl.java                  # +ExtractEntities impl
services/entity-catalog/.../AliasAutomatonProvider.java              # NEW
services/entity-catalog/.../db/migration/V17__User_Event_History_Index.sql  # NEW
services/streaming-signal/.../UserEventRepository.java               # +findRecentByVisitorEntity
services/streaming-signal/.../StreamingSignalServiceImpl.java        # +GetUserHistoryByEntity
services/gateway/.../rest/ExtractController.java                     # NEW — POST /extract
services/gateway/.../datafetcher/UserHistoryDataFetcher.java         # NEW
services/gateway/src/main/resources/schema/schema.graphqls           # +userHistoryByEntity
services/gateway/.../ServletCorsConfiguration.java                   # allow chrome-extension://
frontend/src/App.tsx                                                 # URLSearchParams seeding
```

## 8. Verification

### 8.1 End-to-end loop on alpha

1. **Backend reachability.** `curl -X POST https://<alpha>/extract -d '{"url":"https://example.com","text":"We use Postgres and Kafka with a React front-end."}'` — expect hits for `postgres`, `kafka`, `react` with correct char ranges.
2. **Extension loaded.** `chrome://extensions` → Developer mode → Load unpacked → `extension/dist/`.
3. **Golden path.** Visit any HN thread. Badges render on recognized tech within ~2 s. Click a badge — panel opens with top-3 alternatives, one contrastive relation, empty-first-time "seen before" section. Click **Open in tech-pulse** — new tab lands on `/?q=<name>&mode=search` with results populated.
4. **Event loop in Postgres.** On alpha, `SELECT event_type, entity_id, source, occurred_at FROM user_event WHERE source='extension' ORDER BY received_at DESC LIMIT 10` — view / click / dwell events land with non-null `entity_id`.
5. **Rerank influence.** From popup's "Stats", trigger `discoverTechnologies(sessionId=X, debug: true)`. Engaged entities show positive `session_boost` contribution in `debug.featureValues`.
6. **Seen-before.** Visit a second page mentioning the same entity — "seen before" now lists the first URL.
7. **Regression.** Web UI at `/` still defaults to `kubernetes`/`search`; `/?q=rust&mode=discover` lands on Discover seeded with `rust`.

### 8.2 Quality gates (before any smoke test)

Gradle tests for `entity-catalog` / `streaming-signal` / `gateway`, pipeline pytest quick suite, `frontend` build, `extension` test + build, alpha deploy workflow green.

## 9. Risks

- **Alpha deploy is in-band with the build.** Deploy failures block smoke testing. *Mitigation:* backend and extension scaffolding run in parallel worktrees; extension's identity + UI layers unit-testable without a live backend.
- **NER latency on long pages.** Long-form articles trigger ~500–800 ms round-trips. *Mitigation:* render progressively (viewport-first), add popup loading indicator. Streaming SSE is v1.
- **CORS from content scripts.** Content scripts send the *host page's* `Origin`, not `chrome-extension://`. *Mitigation:* proxy all network calls through the background service worker via `chrome.runtime.sendMessage`.
- **Real rerank data mix.** Extension events flow into nightly LightGBM retrain. *Mitigation:* engagement signal from live browsing is the intended feature; `source='extension'` filter available if the mix ever proves harmful.
- **Aho-Corasick memory.** ~100k aliases ≈ 20 MB heap in `entity-catalog` — comfortable. *Mitigation:* measure in the RPC unit test; fall back to first-letter bucketed lazy load if over budget.
