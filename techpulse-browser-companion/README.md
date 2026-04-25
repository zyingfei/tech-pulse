# TechPulse Browser Companion

TechPulse Browser Companion is a **Manifest V3 Chrome side panel extension** built with [WXT](https://wxt.dev/) + React + TypeScript.

The MVP is intentionally thin:
- Side panel owns UI, identity/settings, privacy guards, and local buffering.
- Backend does all ranking, entity resolution, graph ranking, and recommendations.

## Repo shape

- `entrypoints/background.ts` service-worker entry
- `entrypoints/sidepanel/main.tsx` React bootstrap
- `entrypoints/sidepanel/App.tsx` UI shell and event dispatch
- `entrypoints/sidepanel.html` side panel host
- `src/background/*` coordinator, storage, identity, config, backend client, event queue
- `src/content/*` extractor and policy helpers
- `src/sidepanel/{state,components}` typed UI modules
- `src/shared/*` contracts, storage, utils, privacy boundaries, schemas
- `fixtures/` sample backend responses
- `tests/` unit tests for extractor helpers, policy, queue, and sidepanel states
- `docs/` local dev and test notes

## High-level flow

1. User opens side panel and taps **Analyze this page**.
2. Side panel sends `ANALYZE_ACTIVE_PAGE` to service worker.
3. Background validates active tab and policy (`src/content/pageAccessPolicy.ts`).
4. Background injects `extractPageSnapshot` with `chrome.scripting.executeScript` and applies extraction caps.
5. Service worker sends `POST /api/browser/annotate-page` via façade client.
6. Side panel renders backend response cards by category.
7. Interaction events are emitted to background and queued for `POST /api/browser/events:batch`.

## Why thin client

The extension intentionally avoids local ML/recommender work:
- no local vector search
- no local ranking engine
- no local entity resolution

All analysis intelligence remains in TechPulse browser façade endpoints.

## Permissions

Declared in `wxt.config.ts`:

- `activeTab`
- `scripting`
- `sidePanel`
- `storage`

No static `content_scripts`, no `tabs`, no history permissions.

Host permissions are restricted to backend host(s) configured at runtime.

## Backend contract boundary

This extension only calls:
- `GET /api/browser/config`
- `POST /api/browser/annotate-page`
- `POST /api/browser/events:batch`

No internal GraphQL/gRPC calls are made from the extension.

For alpha builds, all three endpoints route through the Cloudflare Workers VPC proxy (`techpulse-alpha-proxy.zyingfei.workers.dev`). The Worker preserves the extension's `Origin`, `Cookie`, and `Cf-Access-Jwt-Assertion` headers as it fetches the in-cluster gateway via the VPC service. Gateway-side tracing (OTel → Tempo) captures the full `techpulse.browser.annotate*` span tree including upstream catalog / graph / recommendation gRPC calls — see [`docs/architecture/browser-qualityops-v1.md`](../docs/architecture/browser-qualityops-v1.md) for the observability + replay wiring.

## Privacy and extraction guardrails

- No full DOM capture
- No cookies or localStorage data
- No screenshots
- No hidden-input/value collection
- Optional selected text and bounded visible text only
- Extraction caps:
  - visible text: 40,000 chars
  - selected text: 5,000 chars
  - headings: 50
  - links: 100
- Obvious auth/payment/dashboard/banned-page checks happen before sending any text.
- Raw page text is not persisted in extension storage.

## Environment config

Use `.env` variables prefixed with `WXT_PUBLIC_` (or project env equivalent):

- `WXT_PUBLIC_TECHPULSE_BACKEND_BASE`: base URL for backend façade
- `WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS`: comma-separated host allow-list for `host_permissions`
- `WXT_PUBLIC_TECHPULSE_BUILD_TARGET=alpha` to use the alpha backend default
- `WXT_PUBLIC_TECHPULSE_ALPHA_DOMAIN`: domain suffix for the alpha default
- `WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE`: full alpha host override when needed
- `WXT_PUBLIC_TECHPULSE_USER_EXCLUDED_DOMAINS`: comma-separated domain allow list to exclude
- `WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG=1` to enable internal debug signal in UI

Two env files ship:

- [`.env.example`](.env.example) — template for new contributors.
- [`.env.local`](.env.local) — local dev against the homelab LAN NodePort (`http://192.168.10.133:30080`).
- [`.env.alpha`](.env.alpha) — alpha build targeting the Cloudflare Workers VPC proxy at `https://techpulse-alpha-proxy.zyingfei.workers.dev`. Used by `npm run build:alpha` for the alpha tester distribution. See [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md).

## Security

The extension must never bundle Cloudflare Access service credentials. Do not add
`CF-Access-Client-Id`, `CF-Access-Client-Secret`, `CLIENT_ID`, or `CLIENT_SECRET`
to source, build env, or generated bundles.

Current state: the alpha Workers VPC tunnel is live ([CF Step 1](../deploy/cloudflare/README.md)); Cloudflare Access JWT validation on the gateway is a follow-up (bd `tech-pulse-2c5o`). Until Access is activated, the alpha build hits the Workers proxy unauthenticated. Once Step 4 lands, gateway requests will use `credentials: "include"` so the browser sends the `CF_Authorization` cookie after the user signs in through Cloudflare Access.

`npm run build` (and `npm run build:alpha`) runs `guard:no-secrets`, which greps the built Chrome bundle for Cloudflare Access client credential markers and fails if any are present.

## Local development

- `npm install`
- `npm run dev` for watch build
- `npm run build` for release-like output (writes to `.output/chrome-mv3/`)
- `npm run build:alpha` for the alpha tester distribution targeting the Workers VPC proxy (writes to `.output-alpha/chrome-mv3/`)
- `npm run compile` for strict TypeScript check
- `npm test` for unit tests
- `npm run validate:fixtures` to run fixture/schema contract check

### Quality loops (QualityOps v1)

Workstream D wires the companion into the repo's QualityOps spine — see [`docs/architecture/browser-qualityops-v1.md`](../docs/architecture/browser-qualityops-v1.md). The operator `quality/README.md` lands with PR #147.

- `npm run quality:capture` — Playwright refresh of golden snapshots from `quality/fixtures/browser-capture/`
- `npm run quality:replay:browser` — offline replay against captured snapshots, emits `quality-run/v1` JSON
- `npm run quality:e2e` — Playwright extension e2e loading ui-e2e fixtures

Cross-repo commands `npm run quality:fast` / `quality:replay` / `quality:report` delegate to `scripts/quality/*.sh` at the repo root.

## Loading unpacked locally

Build first, then load `.output/chrome-mv3` (or `.output-alpha/chrome-mv3` for the alpha build) in Chrome Extensions (Developer mode).

## Notes

- First render uses fixture response `fixtures/sampleAnnotationResponse.json`.
- Fixture and runtime responses follow JSON schema contracts under `src/shared/contracts/schemas`.
