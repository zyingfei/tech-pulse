# Architecture Decisions

## Core boundaries

- **Side panel (React)** handles UI states and interaction intent.
- **Background service worker** owns:
  - policy checks
  - content-script-style extraction via `chrome.scripting.executeScript`
  - backend network calls
  - event queueing and retry/backoff
- **Content snapshot code** in `src/content` is only executed on-demand during explicit analyze.

## Thin-client rationale

The extension keeps only stable local concerns:
- identity/session IDs
- config cache
- event queue persistence
- privacy controls

All semantic analysis (entity resolution, alternatives, graph links, bridge suggestions, memory recall, ranking) is delegated to TechPulse façade endpoints.

## Event model

Typed events (`src/shared/contracts/events.ts`) are split by transport intent:
- immediate: click/dismiss/page analyzed
- impression: buffered + deduped
- dwell: only flushed when tab is actively matching the current active tab

## Security and privacy defaults

- no broad content-script matching
- no DOM snapshots stored
- no hidden values, cookies, local storage, or screenshots collected
- extraction bounded and redaction-first
