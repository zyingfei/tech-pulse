# Browser QualityOps v1

**Status:** draft — not yet executed.
**Integration branch:** `feat/browser-qualityops-spine` (single final PR).
**Mission:** turn browser companion + browser-ranking quality into a product
surface so every change produces a reproducible report and alpha promotion
follows a defined path, not "manual vibes."

This document is the source of truth. Every benchmark, fixture, smoke,
sweep, alpha URL set, and data quality check must be registered in
`quality/registry.yaml` or it does not exist. New fixture formats without
registry entries are not allowed.

## Problem statement

Today's quality work is scattered. `BridgeFilterSweepEval` and
`MentionClassifierSweepEval` live in gateway tests (#129, #130). The
browser companion has unit/e2e tests but no golden capture corpus. Alpha
validation relies on SSH into the k3s node and manual curl/kubectl. Each
layer has its own fixture shapes and report formats. There is no way to
answer "did HEAD regress browser quality vs `main`?" without reading PR
bodies.

The QualityOps spine fixes that without ripping out the deterministic
ranking/filter logic that actually works. Deterministic stays as the
**baseline policy and fallback**; future ML ranking enters as a
**shadow** comparable against the baseline on the same corpus.

## Architectural principles

### P1 — one quality registry

`quality/registry.yaml` lists every suite. Each entry has: `owner`,
`tier`, `command`, `artifacts`, `fixtureGlob`, `flags`. See
`quality/registry.yaml` for the initial scaffold.

### P2 — one report schema

Every suite emits `quality-run/v1` JSON:

```json
{
  "schemaVersion": "quality-run/v1",
  "runId": "2026-04-24T12-34-56Z_abcd123",
  "baselineRef": "main",
  "candidateRef": "HEAD",
  "artifactVersions": {
    "catalog": "...",
    "meiliIndex": "...",
    "gatewayImage": "...",
    "extensionBuild": "..."
  },
  "suites": [
    {
      "name": "browser_capture",
      "status": "pass|fail|warn",
      "metrics": {},
      "regressions": [],
      "artifacts": []
    }
  ],
  "decision": {
    "verdict": "promote|reject|manual_review",
    "reasons": []
  }
}
```

The schema lives in `quality/schemas/quality-run.schema.json` and is
validated by CI. Aggregation tools in `scripts/quality/` consume this
shape across suites.

### P3 — deterministic remains baseline

We keep deterministic policy for active use; ML ranking is a shadow.
Report fields:

```json
{
  "rankers": {
    "active": "deterministic_v1",
    "shadow": "ml_ltr_v0",
    "rankDiff": [],
    "latencyDelta": "..."
  }
}
```

No ML ranker becomes active in this PR. Promotion criteria are defined
in §"ML promotion gates" below.

### P4 — tiered validation, narrowest route

| Tier | Runs on | Trigger |
|---|---|---|
| 0 Contract | compile, unit, fixture-schema | every PR push |
| 1 Offline replay | capture diff, linking sweeps, baseline-vs-candidate | every PR push |
| 2 Hermetic package | build artifact, test the artifact | before alpha |
| 3 Alpha API replay | POST golden snapshots at candidate alpha | on alpha deploy |
| 4 Alpha browser e2e | Playwright through extension | after Tier 1–3 pass |
| 5 Alpha canary/shadow | baseline vs candidate, side-by-side | ranking / model changes only |

Changes are routed to the narrowest applicable tier based on changed
paths — see §"Change-type routing" below.

### P5 — fixtures declare expectations, not stopwords

Production code must not carry hidden stopword lists. Expectations
(`expectedAnchors`, `forbiddenAnchors`, `maxForbiddenAnchors`,
`minExpectedAnchorRecall`) go in fixture metadata; replay harnesses
enforce them.

## Lifecycle

```
capture → snapshot validation → candidate generation → linking/ranking
      → UI grouping/rendering → offline replay → alpha smoke
      → shadow/canary observation → promotion decision
```

Each arrow is a suite. Each suite has an owner and a tier in the
registry.

## Source tree

```
docs/architecture/browser-qualityops-v1.md    # this doc
docs/testing.md                                # updated to point here
quality/registry.yaml                          # suite index
quality/schemas/quality-run.schema.json
quality/schemas/capture-fixture.schema.json
quality/schemas/linking-fixture.schema.json
quality/fixtures/browser-capture/**
quality/fixtures/gateway-linking/**
quality/fixtures/ui-e2e/**
quality/reports/                               # .gitignored except samples
scripts/quality/
  run.sh         # top-level dispatcher
  replay.sh      # offline baseline-vs-candidate
  capture.sh     # browser capture refresh
  alpha_deploy.sh
  alpha_compare.sh
  report.sh      # generate PR-ready summary
```

## CLI surface

One command family, delegated to Gradle/npm/kubectl internally:

```bash
npm run quality:fast                           # tier 0+1 local loop
npm run quality:replay -- --baseline main --candidate HEAD
npm run quality:capture -- --suite golden
npm run quality:gateway                        # gateway sweeps only
npm run quality:package                        # tier 2
npm run quality:alpha:deploy -- --auto         # route by change-type
npm run quality:alpha:compare                  # baseline vs candidate
npm run quality:report                         # final PR summary
```

Engineers do not need to remember 12 separate commands.

## Change-type routing

```
extension-only change:
  build extension → browser e2e against existing alpha backend
  NO backend deploy

gateway-only change:
  build candidate gateway image → deploy candidate-only
  replay captured snapshots → minimal browser e2e

catalog/alias/data change:
  run data quality gates → rebuild affected index only
  deploy candidate data/index if needed → replay snapshots → browser e2e

pipeline/training change:
  run scoped pipeline stages only → compare derived artifact versions
  replay snapshots → browser e2e only after data gates pass
```

The orchestrator (`scripts/quality/alpha_deploy.sh --auto`) detects
changed paths via `git diff --name-only origin/main...HEAD` and picks
the narrowest route. Full pipeline re-runs only when
`pipeline/src/**` or seed files change.

## Fixture standard

Each fixture is a JSON file with this header:

```json
{
  "id": "openai-codex-harness",
  "kind": "browser_capture|gateway_linking|ui_e2e",
  "url": "https://...",
  "labels": ["article", "code-heavy", "vendor-site"],
  "input": { "snapshotPath": "snapshot.json" },
  "expect": {
    "outcome": "render|block|partial",
    "expectedAnchors": [...],
    "forbiddenAnchors": [...],
    "maxForbiddenAnchors": 0,
    "minExpectedAnchorRecall": 0.67
  }
}
```

Schema enforced by `quality/schemas/*.schema.json`.

## Standardized metrics

### Capture
`primaryTextLength, visibleTextLength, primaryToVisibleRatio,
headingCount, linkCount, textPerLinkRatio, captureKind,
readabilityParseSucceeded, chromeNoiseTermsPresent,
articleExpectedTermsPresent`

### Linking
`expectedAnchorRecall, forbiddenAnchorCount, topEntityScore,
anchorCount, unknownTechSpanCount, bodyOnlyAnchorCount,
titleHeadingAnchorCount, bridgeSuggestionCount,
unsupportedBridgeCount`

### UI
`panelState (ready|partial|empty|blocked|error), timeToReadyMs,
cardCount, groupedTabVisible, debugReportDownloadable,
requestIdPresent`

### Alpha runtime (Prometheus-scraped, OTel-traced)
`annotate_latency_p50/p95, annotate_error_rate,
empty_result_rate, blocked_rate_by_reason,
weak_result_suppressed_rate, expected_anchor_recall_on_golden,
forbidden_anchor_rate_on_golden`

## Alpha promotion runbook

### Before deploy

```bash
npm run quality:fast
npm run quality:replay -- --baseline main --candidate HEAD
npm run quality:package
```

Required gates:
- No schema failures
- No forbidden-anchor increase
- No e2e fixture regression
- No critical data quality failure
- Quality report generated

### Deploy candidate

```bash
npm run quality:alpha:deploy -- --auto --run-id <quality-run-id>
```

Script responsibilities:
- detect changed components
- build only required images/artifacts
- apply candidate overlay
- wait for health
- record image digests + config versions

### Validate candidate

```bash
npm run quality:alpha:api-replay -- --run-id <quality-run-id>
npm run quality:alpha:e2e -- --run-id <quality-run-id>
npm run quality:alpha:report -- --run-id <quality-run-id>
```

### Promote or reject

Promote: update alpha baseline to candidate; attach report to PR.
Reject: leave candidate for debugging if requested; open regression
notes.

## ML promotion gates

An ML ranker cannot move from shadow to active until:

- offline golden corpus: no forbidden-anchor regression
- offline replay: beats deterministic on aggregate metric set
- alpha shadow: no empty-result increase
- alpha browser e2e: no panel-state regression
- latency: within budget
- explainability: feature attribution + reason codes present
- fallback: deterministic ranker still available behind a flag

## Workstreams

See `.claude/worker-briefs/qualityops-*.md` for one brief per
workstream. Dependencies:

| Workstream | Depends on | Parallelizable after |
|---|---|---|
| A. Docs + registry | — | — (start here) |
| B. Report schema + CLI | A | A merged |
| C. Fixture migration | A | A merged |
| D. Browser capture/e2e harness | A, C | A + C merged |
| E. Gateway replay/sweeps | A, C | A + C merged |
| F. Data/index quality gates | A | A merged |
| G. Shadow ranker standardization | B, E | B + E merged |
| H. Alpha promotion workflow | B, D, E | B/D/E merged |
| I. CI integration | B, D, E, F | B/D/E/F merged |

All workstreams funnel their commits into
**`feat/browser-qualityops-spine`**. Exactly **one** final PR.

## Definition of done

1. Every existing browser/gateway quality gate is discoverable from
   `quality/registry.yaml`.
2. `npm run quality:fast` runs the local loop.
3. `npm run quality:replay` produces baseline-vs-candidate offline
   reports.
4. Gateway sweeps + browser fixture evals emit the shared
   `quality-run/v1` schema.
5. `scripts/quality/alpha_deploy.sh --auto` chooses changed components
   instead of always full-deploying.
6. Alpha validation emits a baseline-vs-candidate report. Manual
   inspection is optional.
7. Final PR includes a generated quality report.
8. Deterministic ranking is explicitly documented as baseline/fallback.
   ML shadow path is standardized.
9. `docs/testing.md` points engineers here.

## Explicit non-goals for v1

- Do not combine with a major parsing rewrite, ML model launch, or
  large catalog expansion in the same PR.
- Do not add new fixture formats without registry entries.
- Do not let the orchestrator create many PRs. Parallel work, single
  final PR.

## References

- PR #102: tracing foundation — observability sibling to this spine
- PR #129 / #130: existing sweep harnesses (bridge filter / mention
  classifier) — to be wrapped by the registry, not replaced
- PR #131: catalog expansion — triggers the "catalog/alias/data" change
  route in §"Change-type routing"
- PR #136: `scripts/tracing-smoke.sh` — the model for "one-script
  validation with actionable diagnostics"; this spine generalizes that
  pattern
- PR #145: companion alpha build — the build-target seam the e2e
  harness will use
