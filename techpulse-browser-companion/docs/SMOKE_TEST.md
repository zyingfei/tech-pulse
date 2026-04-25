# Smoke Test: Unpacked Load

Real Google Chrome on macOS now ignores automated `--load-extension` and
`--disable-extensions-except` flows for unpacked extensions, so the manual
Chrome UI path below remains the supported human smoke flow. Automated local
e2e uses Chrome for Testing instead.

This extension is a WXT side-panel extension and builds to `.output/chrome-mv3`.

1. Install dependencies:
   - `npm install`
2. Build once for Chrome:
   - `npm run build`
3. Open Chrome and go to `chrome://extensions`.
4. Enable **Developer mode**.
5. Click **Load unpacked** and pick `.output/chrome-mv3`.
6. Open a normal technical page (for example, a docs page).
7. Open the side panel:
   - Click the extension icon in toolbar or pin the extension.
   - Open the side panel UI.
8. Click **Analyze this page**.
9. Verify:
   - analyze request is sent only after click
   - blocked states appear for login/billing/settings flows
   - link-index or broad hub pages are blocked or suppressed instead of showing junk cards
   - allowed article/reference pages render a `Map` tab with clustered cards plus a `Details` tab with diagnostics
   - **Download Debug Report** writes a JSON report to the default Downloads folder after any attempt
   - no inline content overlays are injected in the web page

For backend-driven behavior use a reachable backend and set:
- `WXT_PUBLIC_TECHPULSE_BACKEND_BASE`
- `WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS`

## Automated E2E

The repo includes a Chrome for Testing + Playwright harness that keeps the
browser binary in a repo-local cache and launches the unpacked extension with
automation-safe flags.

1. Install dependencies:
   - `npm install`
2. Run the deterministic local harness:
   - `npm run e2e`
3. Run the same flow against alpha:
   - `npm run e2e:alpha`

What `npm run e2e` does:
- installs Chrome for Testing into `.cache/chrome-for-testing` if needed
- builds `.output/chrome-mv3` with e2e host permissions for the backend plus the local fixture page
- runs Playwright specs that cover three layers:
  - tab-hosted sidepanel UI smoke
  - a sidepanel-to-service-worker `TP_E2E_PING` messaging canary
  - the analyze pipeline through a gated service-worker `analyzeTab(tabId)` test hook

Useful environment overrides:
- `TECHPULSE_CFT_BUILD_ID`
  Defaults to `stable` and selects which Chrome for Testing build to install.
- `TECHPULSE_E2E_BACKEND_BASE`
  Overrides the backend base URL. Default is `http://127.0.0.1:33080` for stub mode. Alpha mode requires `TECHPULSE_E2E_BACKEND_BASE`.
- `TECHPULSE_E2E_PAGE_BASE`
  Overrides the local fixture page host. Default is `http://127.0.0.1:33173`.
- `TECHPULSE_E2E_HEADLESS=1`
  Runs the browser headlessly instead of the default headed local mode.

The manual Chrome flow above is still the right choice when you want to inspect
the actual toolbar/side-panel experience in the daily-driver browser.

## Offline Quality Evaluation

The extension now includes a browser-free replay harness for quality checks. It
replays saved snapshot/annotation fixtures through two pipelines:

- `baseline`: the earlier flat overview with looser weak-result suppression
- `candidate`: the current capture-aware suppression plus clustered map view

1. Validate and summarize the quality corpus:
   - `npm run capture:quality-fixtures`
2. Run the offline replay evaluator:
   - `npm run eval:quality`

`npm run eval:quality` prints:
- a per-case baseline vs candidate comparison packet
- a verdict summary
- `accepted: true|false`

Judge behavior:
- if `OPENAI_API_KEY` is present, the script asks an OpenAI model to judge each case
- otherwise it falls back to a deterministic rubric so the replay still runs in CI/local shells without a browser
