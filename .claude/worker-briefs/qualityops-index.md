# QualityOps workstream index

Source of truth: `docs/architecture/browser-qualityops-v1.md`.
Integration branch: **`feat/browser-qualityops-spine`** — every workstream
commits here. Exactly one final PR.

Dispatch order and parallelism:

| # | Brief | Workstream | Depends on | Status |
|---|---|---|---|---|
| A | `qualityops-A-docs-registry.md` | Docs + registry | — | planning done (this PR) |
| B | `qualityops-B-schema-cli.md` | Report schema + CLI | A | |
| C | `qualityops-C-fixture-migration.md` | Fixture normalization | A | |
| D | `qualityops-D-browser-capture.md` | Browser capture + e2e harness | A, C | |
| E | `qualityops-E-gateway-replay.md` | Gateway replay + sweeps | A, C | |
| F | `qualityops-F-data-gates.md` | Data / index quality gates | A | |
| G | `qualityops-G-shadow-ranker.md` | Shadow ranker standardization | B, E | |
| H | `qualityops-H-alpha-promotion.md` | Alpha promotion workflow | B, D, E | |
| I | `qualityops-I-ci.md` | CI integration | B, D, E, F | |

**Parallel plan:** after A lands (this PR), B + C + F can run in parallel.
Once C merges, D + E can start. G, H, I gate on the earlier set.

**Rules for every workstream:**

1. Behavior-preserving by default. New behavior behind flags unless the
   change is instrumentation or test-harness cleanup.
2. Every suite added must appear in `quality/registry.yaml`.
3. Every suite output must conform to `quality-run/v1` schema.
4. No new fixture format without a `quality/schemas/*.schema.json`
   entry.
5. Commit to the **integration branch** `feat/browser-qualityops-spine`,
   not to separate feature branches. Workers use Codex worktrees for
   isolation but squash-commit to the integration branch.
6. Each worker produces a short PR-body-ready summary at
   `quality/reports/<runId>/workstream-<letter>.md`.
