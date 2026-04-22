# Eval harness — `data-quality-v1` Stream D

This directory holds the prompt templates and spec for the multi-slice
eval harness introduced in `data-quality-v1`.

## Files

- `prompts/gen_training_queries.md` — template for generating `queries.csv`.
- `prompts/gen_ground_truth.md` — template for generating `ground_truth.csv`
  given a catalog snapshot.
- `prompts/judge_results.md` — template for judging `combined.csv` into
  `judged_combined.csv`.

Ground-truth and eval output are separate CSVs with a shared row shape —
they merge at judge time, not at eval time.

## CSV row shape

Both the generated ground-truth CSV and the CLI-produced eval CSVs share
one canonical header:

```
query,intent,persona,time_context,expected_entity,rank,relevance,
relation_type,reason,negative,scorer,score,reason_codes,top_feature,
user_relevance,user_comment
```

- `query`…`negative` come from `queries.csv`.
- `expected_entity`, `rank`, `relevance`, `relation_type`, `reason` live
  in `ground_truth.csv` (human-authored via LLM prompt).
- `scorer`, `score`, `reason_codes`, `top_feature` live in the eval
  output (populated from `discoverTechnologies` debug response).
- `user_relevance`, `user_comment` are blank in both — the judge fills
  them in on `combined.csv` → `judged_combined.csv`.

Eval-time `rank` is the ranked position returned by the scorer; judge-time
`rank` (from ground_truth) is the ideal rank for the `expected_entity`. The
columns intentionally overlap: the join is `query × expected_entity` and the
judge reconciles the two rank columns in `user_comment` / `user_relevance`.

## Running the CLI

```bash
uv run python pipeline/src/run_eval_queries.py \
    --queries data/eval/queries.csv \
    --output  data/eval/$(date +%Y%m%d-%H%M)/ \
    --gateway-url http://192.168.10.133:30080/graphql \
    --limit 20 \
    --scorers active,shadow,baseline-linear
```

Self-throttles at 500 ms between HTTP calls. Per-scorer failure is isolated:
other scorers continue, errors are recorded in `metadata.json`.

## D1 shadow-null investigation — no-op fix

An earlier plan revision flagged `shadowItems: null` as a live regression
in Discover and suggested patching `RecommendationServiceImpl` /
`DiscoverTechnologiesDatafetcher`. Empirical reproduction against alpha
(see commit log for the full matrix) showed the mechanism works correctly
across all eight tested combinations of `scorer ∈ {unset, active, shadow}`
× `includeShadow ∈ {true, false}`:

- `includeShadow: true` → `shadowItems` populated, `shadowMetadata.modelVersion`
  set to the non-primary scorer (engagement-lgbm-v1 when primary is baseline-linear,
  and vice versa).
- `includeShadow: false` → `shadowItems: null`, `shadowMetadata: null`. This is
  the correct contract — the frontend must request shadow explicitly.

`model_registry_entry` already contains a `status='shadow'` row
(`engagement-lgbm-v1`, PR #67 training pipeline), so `ScorerFactory.resolveByStatus`
is not falling back to the empty-model_id LinearScorer path.

Stream D therefore ships only the BDD scenario locking in the contract and
this note — no recommendation-service or gateway code change.
