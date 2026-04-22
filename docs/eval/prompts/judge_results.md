# Judge TechPulse recommendation results

For each row in the attached `combined.csv` (columns include `query`,
`scorer`, `rank`, `entity_id`, `canonical_name`, `score`, `reason_codes`),
score the result on relevance to the query.

## Fill these two columns in-place

- `user_relevance`: integer 1-5
  - 5: a perfect answer to the query
  - 4: clearly relevant and would satisfy most users
  - 3: related but not the obvious best answer
  - 2: tangentially related; a user would likely skip it
  - 1: wrong / not an answer to this query

- `user_comment`: one short sentence, ONLY when `user_relevance < 3`,
  explaining what's wrong. Leave empty for `user_relevance >= 3`.

## Rules

- Do NOT penalize lower ranks for being below the top; score each row
  INDEPENDENTLY on relevance to the query itself.
- If `ground_truth.csv` is provided alongside, let it inform but not
  dictate (ground truth is a reference, not gospel).
- If a query has `negative` entities listed in `queries.csv`, any
  appearance of those in any rank is automatically `user_relevance=1`
  with `user_comment="query-negative entity"`.
- If `canonical_name` matches any entry in `data/seeds/entity_stop_phrases.yaml`,
  auto-score `user_relevance=1` with `user_comment="phantom stop-phrase"`.

## Output

Return the complete CSV (all original columns + filled `user_relevance`
+ `user_comment`). Preserve row order. No preamble. No commentary.

## Metadata header

Prepend exactly these three lines before the CSV header:
```
# judge: claude-haiku-4-5
# rubric: docs/eval/prompts/judge_results.md
# run_at: <ISO-8601 timestamp>
```
