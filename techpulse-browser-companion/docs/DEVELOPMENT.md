# Local Development & Manual Testing

End-to-end guide for installing the dev build of the TechPulse Browser
Companion in Chrome and pointing it at a real backend.

## Prerequisites

- Node.js 20+ and npm
- Google Chrome (or any Chromium-based browser with Manifest V3 + side panel)
- A reachable TechPulse gateway. Three options, in order of convenience:
  - **Alpha K3s** — `http://<ALPHA_NODE_IP>:30080`
  - **Validation host** — `http://<LAN_HOST>:8080`
    (full docker-compose stack, closest to production)
  - **Local docker-compose** — `cd deploy && docker-compose up gateway` →
    `http://localhost:8080`

## Choose a build location

There are several worktrees for the companion. Use:

```
$REPO/techpulse-browser-companion
```

(or, when working off a feature branch in a separate worktree:
`$REPO/<worktree-name>/techpulse-browser-companion`).

Stale worktrees are easy to confuse — `git log --oneline -1` to confirm
you're on the branch you mean to test.

## 1. Install dependencies

```bash
cd techpulse-browser-companion
npm install
```

## 2. Point the extension at a backend

`wxt.config.ts` reads the gateway URL at build time from environment
variables (or `.env.local` in this directory). The same value is used to
populate `host_permissions` in the generated manifest, so the extension
is allowed to fetch from that origin.

Create `.env.local`:

```bash
# Alpha K3s
cat > .env.local <<'EOF'
WXT_PUBLIC_TECHPULSE_BACKEND_BASE=http://<ALPHA_NODE_IP>:30080
WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS=http://<ALPHA_NODE_IP>:30080
WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG=1
EOF
```

`.env.local` is gitignored (matches the repo-root `.env.*` rule), safe
to keep machine-specific overrides there.

Available `WXT_PUBLIC_*` flags:

| variable | purpose |
|---|---|
| `WXT_PUBLIC_TECHPULSE_BACKEND_BASE` | gateway URL the extension calls |
| `WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS` | comma-separated values added to `host_permissions` (usually same as base) |
| `WXT_PUBLIC_TECHPULSE_USER_EXCLUDED_DOMAINS` | comma-separated domains to skip (policy block) |
| `WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG` | `1` enables the debug footer in the side panel and downloadable debug JSON |

## 3. Build

```bash
npm run build       # one-shot → .output/chrome-mv3/
npm run dev         # rebuild on save (preferred while iterating)
```

Verify the env propagated:

```bash
grep -o '"host_permissions":\[[^]]*\]' .output/chrome-mv3/manifest.json
# expected: ["http://<ALPHA_NODE_IP>:30080/*"]   (or whichever URL you set)
```

If you see `https://api.techpulse.example/*`, the env var didn't load —
double-check `.env.local` exists in this directory and rebuild.

## Alpha build

Local development continues to use `.env.local`, which is intentionally
machine-specific and often points at a LAN NodePort gateway. Alpha
distribution builds should provide the Access-protected alpha hostname
through environment variables:

```bash
export WXT_PUBLIC_TECHPULSE_BACKEND_BASE=https://alpha.techpulse.example
export WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS=https://alpha.techpulse.example
npm run build:alpha
```

The alpha build uses `WXT_MODE=alpha`, points the companion at
the configured Access-protected alpha hostname, and writes to
`.output-alpha/chrome-mv3/` so it does not replace the local build in
`.output/chrome-mv3/`.

Verify the alpha manifest before loading it:

```bash
grep -o '"host_permissions":\[[^]]*\]' .output-alpha/chrome-mv3/manifest.json
# expected: ["https://alpha.techpulse.example/*"]   (or whichever URL you set)
```

## 4. Load (or reload) in Chrome

**First install:**

1. `chrome://extensions`
2. Toggle **Developer mode** (top right)
3. **Load unpacked** → select `<this dir>/.output/chrome-mv3`
4. Accept any permission prompts (`tabs` shows as "Read your browsing history")

**After every rebuild:**

- Click the reload (↻) icon on the TechPulse card in `chrome://extensions`,
  or remove + re-load if the manifest changed (e.g. permission added).

`npm run dev` watches and rebuilds, but Chrome will not auto-reload the
extension — you still need to click reload in `chrome://extensions`.

## 5. Test the analyze flow

1. Open any https page (e.g. `https://github.com/postgres/postgres`).
2. Click the TechPulse icon → side panel opens.
3. Click **Analyze this page**.
4. Expected outcomes:
   - **Cards appear** — backend reached, entities returned. Done.
   - **Blocked: sensitive_page** — page contains a visible password input
     (login page). Try a different page.
   - **Blocked: page_shape_index** *(only on builds with the page-shape
     guard from #83 / pre-#84 unblock)* — feed-style page; pick an
     article URL.
   - **Error: Network error reaching backend at <url>: …** — gateway is
     unreachable from this machine. Verify it's running and accessible
     (e.g. `curl http://<ALPHA_NODE_IP>:30080/api/browser/config`).
   - **Error: Backend <url> returned HTTP <code>: …** — backend reached
     but returned a non-2xx response. Read the message; usually a config
     or model issue.

## Debug JSON downloads

With `WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG=1`, the side panel offers a
"Download debug" button after each analyze. The file lands in
`~/Downloads/techpulse-debug-<host>-<timestamp>.json` and contains:

- `state` — `ok`, `blocked`, or `error`
- `page` — URL/title at request time
- `snapshot` — extracted text/links/headings (truncated)
- `diagnostics` — access decision, capture classification, sanity filter
- `result.blockedReason` / `result.error` — reason if not `ok`
- `events` — stage transitions

Useful when reporting issues: paste the JSON and someone reading the
log can usually tell you what blocked from the `result` and `diagnostics`
fields alone.

Dense retrieval candidate generation is shadowed by default; use
`techpulse.browser.dense-retrieval.*` in the gateway config to tune its
thresholds or promote it into active ranking.

## Common commands

- `npm run compile` – strict `tsc` check
- `npm test` – Vitest unit suite (vitest must run from this dir, not the
  repo root, or it picks up sibling worktrees)
- `npm run build` – produce `.output/chrome-mv3`
- `npm run validate:fixtures` – validate fixture JSON against schemas

## Test matrix (unit)

- Extraction helpers (`extractPageSnapshot`, including the visible-input
  password detector)
- Policy checker (`pageAccessPolicy`)
- Page-shape classifier
- Event queue behavior (dedupe/retry ordering)
- Backend client error surfacing (network + HTTP)
- Fixture schema validation
- Side panel render-state transitions

## Troubleshooting

**Service worker fails to register, "Cannot read properties of undefined (reading 'onAlarm')"**
→ The manifest is missing the `alarms` permission. Should not happen on
recent builds; if it does, check `wxt.config.ts` `permissions:` array.

**Side panel says "unsupportedProtocol: Invalid URL"**
→ `chrome.tabs.get(tabId).url` came back empty. Means the `tabs`
permission isn't granted (or wasn't in the manifest at install time).
Remove + reload the extension from `chrome://extensions`.

**Side panel says "Network error reaching backend at …"**
→ Backend not reachable, or the URL isn't in `host_permissions`.
Confirm the URL with the `grep` from step 3, then `curl` the
`/api/browser/config` endpoint from this machine to confirm it's up.

**Side panel says "Backend … returned HTTP 503: …"**
→ Backend reached but in a degraded state. Check the gateway logs.
