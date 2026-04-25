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
