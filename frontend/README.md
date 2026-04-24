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

The Terraform module in `deploy/cloudflare/terraform` can create a
Cloudflare Pages project for this frontend. It builds from this
directory, publishes `dist`, and compiles `VITE_GRAPHQL_ENDPOINT` to the
Cloudflare Access-protected alpha GraphQL URL.

The GraphQL client sends credentials for same-origin and non-local
alpha requests, so an authenticated alpha tester's `CF_Authorization`
cookie is forwarded when the frontend is served from `*.pages.dev` or a
Pages custom domain. Localhost cross-origin dev keeps the browser
default to avoid stricter local CORS requirements.
