# dq-v1 eval protocol

This directory holds the benchmark + metrics for data-quality-v1.
Design goal: **measure ranker quality without cheating** — i.e. without
iterating on the same data we report final numbers against.

The [BGE comparison](../../data/eval/20261227-0100/README.md) replays
the saved active ranking and runs a separate 50-candidate catalog experiment.
The [blend comparison](../../data/eval/20261231-2100/README.md) tests the
semantic Search path and a reranker that adds to the order instead of replacing it.
The [instruction model comparison](../../data/eval/20270101-0700/README.md) adds 258 fresh
queries with draft grades and a wider catalog.
See [reproduction steps](../../services/reranker/README.md) for the models and commands.

## Files

| File | Source | Purpose |
|---|---|---|
| `data/eval/queries.csv` | Haiku sub-agent + orchestrator review | 80 queries across 4 slices (trend, alternative, cloud-infra, company-lineage); has a `split` column {train, val, test} stratified by intent |
| `data/eval/ground_truth.csv` | Haiku sub-agent | ~340 expected-entity rows with graded relevance 1–5 |
| `docs/eval/TEST_FINGERPRINT.txt` | Build-time hash | SHA-256 of the 16 test queries; any change visible in PR diff |
| `data/eval/<timestamp>/combined.csv` | `run_eval_queries.py` | Raw eval output: (query × scorer × rank) against alpha GraphQL |
| `data/eval/<timestamp>/metrics.json` | `compute_eval_metrics.py` | Per (split × scorer) NDCG@5, MRR, Recall@10, Precision@5, Negative-leak |
| `data/eval/<timestamp>/judged_combined.csv` | Haiku judge | `user_relevance` (1–5) per row, from `judge_results.md` prompt |
| `docs/eval/prompts/*.md` | Hand-written | Template prompts for query generation, ground-truth generation, judging |

## Splits

- **Train (60%, 48 queries)** — iterate freely. Change semantic threshold,
  MIN_SOURCE_COUNT, top-K, whatever. Re-run as often as you want.
- **Val (20%, 16 queries)** — pick final config once per decision point.
  If you pick based on val and then re-tune, val has leaked into training.
- **Test (20%, 16 queries)** — run ONCE at the end of a PR. Any iteration
  whose trigger is a test-split number is cheating. Period.

Stratified by intent so every slice gets train/val/test representation.
Deterministic seed (2026-04-22) so the split is reproducible.

## Metrics

All computed in `compute_eval_metrics.py`.

- **NDCG@5** — graded DCG using relevance 1-5 from ground_truth.
  Best when results at the top should have the highest judge-relevance.
- **MRR** — reciprocal rank of first item with relevance ≥ 3. Captures
  "got the right thing near the top" for single-answer queries.
- **Recall@10** — fraction of high-relevance (≥4) expected entities
  that appeared in top-10. Catches "did we find it at all?"
- **Precision@5** — fraction of top-5 with relevance ≥ 3. Catches
  noise in the winning set.
- **Negative-leak@5** — 1.0 per query where a declared negative entity
  appeared in top-5. Target: 0%.
- **Diversity (ILS)** — planned follow-up once `technology_embedding`
  is queryable from the eval CLI.

## Two-judge agreement (planned)

- Primary judge: Haiku (cost-efficient, consistent).
- Adversarial judge: Sonnet or a third model, on a 10-query sample.
- Report Cohen's κ. If κ < 0.5, the rubric in `judge_results.md` is
  too subjective and must be tightened before numbers mean anything.

Not implemented yet — next iteration.

## Behavioral eval (planned — waiting on dogfood)

`user_event` logs real clicks/dwell. Once ≥1000 sessions accumulate:

1. Session-level split (80/20 train/test).
2. Score each ranker by "did it put clicked items in top-3 for this
   session's queries."
3. No LLM judge needed — user behavior IS the label.

Current `user_event` row count: ~387 (per last probe). Not enough.

## Anti-cheating contract

I (the LLM orchestrator running this PR) commit to:

1. NOT look at `metrics.json` rows where `split == "test"` before the
   final PR handoff.
2. NOT modify `data/eval/queries.csv` without a visible fingerprint bump
   in `docs/eval/TEST_FINGERPRINT.txt`.
3. Use `compute_eval_metrics.py --hide-test` during iteration; only the
   final handback summary reveals test numbers.
4. If a fix lands that changes the algorithm meaningfully, re-run eval
   on train first, val second, then test last — IN THAT ORDER, and only
   once per gate.

## The disciplined offline loop

We are NOT training from large behavioral data yet. Instead, each PR runs
one eval round end-to-end:

1. LLM generates benchmark candidates (one-time, locked via fingerprint).
2. Human/LLM validates labels.
3. Test set is locked (see `TEST_FINGERPRINT.txt`).
4. **Each PR creates an eval round artifact** under `data/eval/<timestamp>/`.
5. We inspect raw failures via `inspect_eval_failures.py`.
6. We improve candidate generation / scoring based on those failures.
7. **Shadow scorer only graduates** after `eval_graduation_gate.py` passes
   on val — i.e. shadow ≥ active + margin on NDCG@5 AND MRR.

Iteration happens on train+val. Test is revealed once per PR.

## Running the eval

```bash
# 1. Call alpha GraphQL for each query × scorer, dump raw results
uv run python pipeline/src/run_eval_queries.py \
    --queries data/eval/queries.csv \
    --ground-truth data/eval/ground_truth.csv \
    --gateway-url http://<ALPHA_NODE_IP>:30080/graphql \
    --output data/eval/$(date +%Y%m%d-%H%M) \
    --limit 20

# 2. Compute principled metrics (hide test by default during iteration)
uv run python pipeline/src/compute_eval_metrics.py \
    --eval-dir data/eval/<timestamp> \
    --hide-test

# 3. Inspect worst-failing queries (train+val only unless --show-test)
uv run python pipeline/src/inspect_eval_failures.py \
    --eval-dir data/eval/<timestamp> \
    --worst-n 10

# 4. Shadow graduation gate (val only during iteration)
uv run python pipeline/src/eval_graduation_gate.py \
    --metrics data/eval/<timestamp>/metrics.json \
    --splits val \
    --margin 0.01

# 5. (Only at end of PR) Reveal test + run the final gate that includes it
uv run python pipeline/src/compute_eval_metrics.py \
    --eval-dir data/eval/<timestamp>
uv run python pipeline/src/eval_graduation_gate.py \
    --metrics data/eval/<timestamp>/metrics.json \
    --splits val,test

# 6. Spawn Haiku judge over combined.csv (produces judged_combined.csv)
# (follow docs/eval/prompts/judge_results.md with combined.csv pasted in)
```
