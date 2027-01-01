# TechPulse Frontend Shell

This directory contains the local discovery UI built with Vite, React, and TypeScript.
It talks directly to the Gateway GraphQL endpoint with generated types from the shared schema.

## Local Run

1. Start the backend stack from the repo root.
   - `make infra`
   - `make dev`
2. Install frontend dependencies.
   - `cd frontend`
   - `npm ci`
3. Configure the GraphQL endpoint if you want to override the default.
   - `VITE_GRAPHQL_ENDPOINT=http://localhost:8080/graphql`
4. Start the UI.
   - `npm run dev`

The UI opens on `http://localhost:5173`.

## GraphQL Codegen

- `npm run codegen` regenerates typed GraphQL artifacts from
  `services/gateway/src/main/resources/schema/schema.graphqls`
- `npm run build` runs codegen, type-checking, and the Vite production build

## Dev Mock Fallback

If the Gateway is unavailable during local development, set:

- `VITE_ENABLE_MOCK_FALLBACK=true`

This keeps the UI visible with clearly marked mock data while preserving the live GraphQL path as the default.

## Test Env Deployment (k3s)

The browser-facing test environment is deployed by the `Non-Local Integration` GitHub Actions workflow.

1. The workflow builds the frontend image from `frontend/Dockerfile`.
2. It loads that image into the self-hosted k3s cluster and applies `deploy/k3s`.
3. The resulting shell is served on `http://<TEST_ENV_HOST>:4173`.
4. The container serves static assets and proxies same-origin `/graphql` to the Gateway, so the browser does not need repo-embedded private hostnames.

If you want to reproduce the k3s deploy manually on the runner host, run `./scripts/build_and_load_frontend_k3s_image.sh` before `make deploy`.

## Cloudflare Pages Alpha

The external alpha UI lives on Cloudflare Pages:

```text
https://techpulse-alpha.pages.dev
```

Pages serves the static Vite bundle. Pages Functions own `/graphql` and
`/api/*`, then forward those requests through the `ALPHA_PROXY` service
binding to the existing `techpulse-alpha-proxy` Worker and its Workers
VPC gateway path.

This is intentionally different from any k3s NodePort at
`http://<ALPHA_NODE_IP>:30173/`. The NodePort remains an internal/static
preview shell. In the alpha profile the gateway requires Cloudflare
Access JWT validation, so direct NodePort `/graphql` calls return `401`
unless a separate internal-auth path is added later.

One-time Cloudflare setup:

```bash
export CLOUDFLARE_ACCOUNT_ID=...
export CLOUDFLARE_API_TOKEN=...

node ../deploy/cloudflare/configure-pages-frontend.mjs
```

Deploy the current frontend bundle:

```bash
npm ci
VITE_GRAPHQL_ENDPOINT=/graphql VITE_ENABLE_MOCK_FALLBACK=false npm run build
npx wrangler pages deploy dist --project-name techpulse-alpha --branch main
```

After creating the Pages Access app, add its AUD tag to the alpha
`cloudflare-access` Kubernetes secret's `audiences` value and restart
`deployment/gateway`. The gateway accepts multiple Access audiences, so
the Pages frontend, standard Worker proxy, and admin proxy can share the
same Spring Security validation path.

## Optional AI briefs in Compare

On the Cloudflare Pages alpha, select two or three technologies and click
**Explain scores**. The cards stay usable if generation fails. The brief is
AI-generated commentary on the four displayed metrics and has no effect
on ranking.

```mermaid
sequenceDiagram
    participant UI as Compare
    participant Edge as Pages Function (Worker)
    participant API as TechPulse gateway
    participant DB as Supabase
    participant AI as OpenAI
    UI->>Edge: POST /api/compare-brief with IDs
    Edge->>API: ALPHA_PROXY with Access credentials
    API-->>Edge: Authorize and return names and scores
    Edge->>DB: Look up sorted IDs
    DB-->>Edge: Saved snapshot and brief, if present
    alt Same scores, names, model and instructions
        Edge-->>UI: Saved brief
    else New or changed comparison
        Edge->>AI: Names and rounded scores
        AI-->>Edge: Short explanation
        Edge-->>UI: New brief
        Edge->>DB: Upsert in background
    end
```

The existing Cloudflare Access and gateway handle identity. Supabase stores
one shared row per selection with catalog IDs, the input snapshot, generated
text and update time. No visitor IDs, credentials or user prompts go into
the cache or model input. Only use this cache for shared catalog data.
A database read failure stops generation. Failed writes can cause the next
request to regenerate, as can simultaneous first requests. Rows persist
until overwritten or deleted.

### Enable on an Access-protected Pages environment

1. Apply [compare_briefs.sql](supabase/compare_briefs.sql) once in a dedicated
   Supabase project. The table has RLS enabled and no browser grants.
2. Configure the Pages Functions runtime with `SUPABASE_URL` (HTTPS project URL),
   `SUPABASE_SECRET_KEY` (a Supabase `sb_secret_` key) and `OPENAI_API_KEY`
   (access to `gpt-4.1-mini`). Use encrypted secrets for both keys. Keep
   these out of Vite and preview environments. The Supabase key has
   project-wide privileges.
3. Confirm Access covers the route and the alpha gateway validates the JWT.
   Configure a Cloudflare rate limit for POST requests to
   `/api/compare-brief` and set provider spending limits before rollout.
4. Build with `VITE_ENABLE_COMPARE_BRIEFS=true VITE_GRAPHQL_ENDPOINT=/graphql npm run build`
   and use the Pages deployment above. The flag controls the UI only.
   Remove the runtime AI key to disable the endpoint. The static k3s build
   and Vite dev server do not run Pages Functions.

Run `node --test tests/compare-brief.test.js` after `npm ci` with Node 22+.
Tests validate the fixed query against the gateway schema and mock external
services. For a deployment check, compare two scored IDs twice in reverse
order. The second brief should say **Saved for these scores** if the data
has stayed the same and the background write has finished.
