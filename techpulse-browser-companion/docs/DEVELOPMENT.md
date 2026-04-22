# Local Development Notes

## Setup

- Node.js and npm available
- `npm install`
- `npm run dev` for iterative sidepanel/build updates

## Common commands

- `npm run compile` – strict `tsc` check
- `npm test` – Vitest unit suite
- `npm run build` – produce `.output/chrome-mv3`
- `npm run validate:fixtures` – validate fixture JSON against schemas

## Runtime flags

- `WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG=1` enables debug footer in side panel (hidden by default)
- `WXT_PUBLIC_TECHPULSE_USER_EXCLUDED_DOMAINS` comma-separated domains for policy blocking

## Current test matrix

- Extraction helpers
- Policy checker
- Event queue behavior (dedupe/retry ordering)
- Fixture schema validation
- Side panel render-state transitions
