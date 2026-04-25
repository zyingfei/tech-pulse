## QualityOps Report

- Run: `sample-tier1`
- Verdict: `reject`
- Refs: `main -> HEAD`
- Reasons: 1 suite(s) failed; 3 suite(s) need manual review

| Suite | Tier | Status | Key metrics |
|---|---:|---|---|
| `bridge_filter_sweep` | 1 | `pass` | tests=1, failures=0, errors=0, skipped=0, exitCode=0, durationSeconds=3 |
| `browser_capture_refresh` | 1 | `fail` | exitCode=1, durationSeconds=3 |
| `browser_capture_replay` | 1 | `warn` | skipped=true, exitCode=0 |
| `catalog_gates` | 1 | `warn` | skipped=true, exitCode=0 |
| `gateway_linking_replay` | 1 | `pass` | tests=2, failures=0, errors=0, skipped=0, exitCode=0, durationSeconds=3 |
| `gateway_ranking_shadow_diff` | 1 | `pass` | exitCode=0, durationSeconds=2 |
| `index_gates` | 1 | `warn` | skipped=true, exitCode=0 |
| `mention_classifier_sweep` | 1 | `pass` | tests=1, failures=0, errors=0, skipped=0, exitCode=0, durationSeconds=1 |

### Regressions
- `browser_capture_replay` `suite-skipped`: suite command delegates to npm run quality:replay, which is the replay orchestrator in this workstream
- `catalog_gates` `suite-skipped`: catalog_gates registry entry is a self-referential placeholder (command re-invokes scripts/quality/run.sh --suite catalog_gates); pending real harness wiring in workstream C/E
- `index_gates` `suite-skipped`: index_gates needs live Meilisearch and the registry entry is a self-referential placeholder; pending harness wiring in workstream C/E
