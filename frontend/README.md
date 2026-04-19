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

## Test Env Preview

For the browser-facing test environment or E2E runs:

1. Set `TEST_ENV_HOST` in the repo root `.env` to the remote Docker host.
2. If you need fresh catalog data, run `make pipeline` and `make seed-postgres` from the repo root first.
3. Optionally override `UI_PREVIEW_GRAPHQL_ENDPOINT` in the root `.env` if the live Gateway is published on a different URL.
4. Run `make ui-preview` from the repo root.
5. Open `http://<TEST_ENV_HOST>:4173`.

The preview target builds the app in a Node 22 container, serves the compiled assets, and wires the browser to the live Gateway GraphQL endpoint. The Gateway allow-list is driven by `UI_PREVIEW_ALLOWED_ORIGIN_PATTERNS`; `make ui-preview` derives a safe default from `TEST_ENV_HOST` when you do not override it.
