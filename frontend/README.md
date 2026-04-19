# TechPulse Frontend Shell

This directory contains the local discovery UI built with Vite, React, and TypeScript.
It talks directly to the Gateway GraphQL endpoint with generated types from the shared schema.

## Local Run

1. Start the backend stack from the repo root.
   - `make infra`
   - `make dev`
2. Install frontend dependencies.
   - `cd frontend`
   - `npm install`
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
