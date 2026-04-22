# Smoke Test: Unpacked Load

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
   - entity/alternative/bridge/etc cards render for allowed pages
   - no inline content overlays are injected in the web page

For backend-driven behavior use a reachable backend and set:
- `WXT_PUBLIC_TECHPULSE_BACKEND_BASE`
- `WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS`

Expected fallback:
- If backend is unavailable, app will render fixture data first and update when responses return.
