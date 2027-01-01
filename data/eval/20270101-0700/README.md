# A reranker that follows instructions, on a wider catalog

**The model is worth having, the catalog matters more.** On 128 queries held back for one
final run, the new order scores .605 NDCG@10 against .513 for the previous blend on the same
50 candidates. A perfect order of today's curated candidates would reach only .440.

**The grades are drafts.** A language model wrote the 258 new queries and graded 26,601
query and result pairs against [this rubric](rubric.md), without seeing which system showed
what. A second run of the grader gave the same grade to 96 to 98% of pairs (weighted kappa
.96), but both runs share the same blind spots, and model graders are known to favour model
rankers. A person has since graded 150 of them, see the next section.

## Checked by a person

A person graded the first five results of the previous blend and of the new order on 20 of the
held-back queries, wide catalog, without seeing the draft grades or which order showed what.

| NDCG@5, 20 queries | Previous blend | New, Qwen | Difference | Queries |
|---|---:|---:|---:|---|
| Person | .662 | .706 | +.044 [−.069, +.154] | 9 up, 7 down |
| Draft grades | .515 | .631 | +.116 [+.008, +.231] | 9 up, 4 down |

**The direction holds, the gain is not proven.** The person and the draft agree exactly on 64% of
the rows and within one step on 99% (weighted kappa .83). The drafts are stricter at the
bottom: 42 rows graded 1 by the person were drafted as 0. Showing a gain of .044 at this
spread would take about 270 queries.

## Held-back queries, one run

The wide catalog is the 13,941 entries that the pipeline's own Wikidata categories and seeds
produce. 8 of the 128 queries have no right answer in any pool and are left out. Intervals
are paired bootstrap 95% (10,000 resamples, seed 42).

| Candidates | Order | NDCG@10 |
|---|---|---:|
| Curated 50 | Today | .224 |
| Curated 50 | Previous blend (20261231-2100) | .238 |
| Curated 50 | **New, Qwen** | .282 |
| Curated 50 | Perfect | .440 |
| Wide 50 | New first stage, no model | .431 |
| Wide 50 | Previous blend | .513 |
| Wide 50 | New, small model taught from Qwen | .555 |
| Wide 50 | **New, Qwen** | **.605** |
| Wide 50 | Perfect | .893 |

| Comparison | Difference | Queries |
|---|---:|---|
| Wide: Qwen vs previous blend | +.092 [+.052, +.132] | 71 up, 27 down |
| Wide: taught small model vs previous blend | +.042 [+.012, +.073] | 60 up, 30 down |
| Wide: same small model untaught, same weight, vs previous blend | −.006 [−.024, +.011] | 36 up, 45 down |
| Curated: Qwen vs today | +.057 [+.021, +.095] | 43 up, 16 down |
| Curated: Qwen vs previous blend | +.044 [+.013, +.076] | 38 up, 21 down |

The first row was written down as the deciding comparison, with the recipe and weights,
before any held-back query was scored. The others were listed as secondary, except the
untaught model, which was added afterwards to see what the teaching did.

## On the project's own labels

Same systems, 64 train and validation queries, whole names, from `ground_truth.csv`.

| Candidates | Order | NDCG@10 | vs previous blend |
|---|---|---:|---:|
| Curated | Today / previous / new | .253 / .280 / .285 | +.006 [−.009, +.020] |
| Wide | Previous blend | .297 | |
| Wide | New, taught small model | .320 | +.023 [+.000, +.046] |
| Wide | New, Qwen | .311 | +.013 [−.011, +.039] |

Here the gain over the previous blend is not clear. These labels name about four answers per
query, and nine of ten results shown from the wide catalog have no label, so right answers
count as misses. That is also why the wide catalog failed validation last time.

## What changed

- **Qwen3-Reranker-0.6B.** It answers yes or no to an instruction that says what counts as
  an alternative. Alone it beats the small models by a wide margin, which ettin-68m and 150m,
  gte-modernbert-base and mxbai-xsmall do not do to each other.
- **The shared part of the prompt is computed once.** 2.6 s for 50 texts became 0.9 s with the
  same scores (correlation above .999).
- **A small copy for ordinary CPUs.** mxbai-rerank-xsmall-v1 was trained for three passes on
  Qwen's scores for 610 other queries. No grade and no project label was used. It keeps about
  half the gain at the old speed.
- **The query reader** now also understands "open source alternative to X", "X or something
  lighter", "X vs", "switching from X", and skips adjectives in front of "alternative".

## Two fixes after the held-back run

Found by looking at the two largest losses above, then measured on 188 development queries (130
new and 64 old, less 5 with no right answer and 1 whose candidates had changed) with draft grades. The held-back numbers on this page
are from **before** these fixes and were not run again.

| Fix, NDCG@10 with Qwen | Difference | Queries |
|---|---:|---|
| Leave out add-ons named after a product that the catalog lacks | +.002 [.000, +.005] | 3 up, 0 down |
| No name bonus for a single lower-case word, unless the query asks who made it | +.005 [+.001, +.009] | 27 up, 1 down |
| Both | +.007 [+.002, +.012] | 29 up, 1 down |

- "Contentful alternatives" put `contentful-management` first, because Contentful is missing.
- "Background job processing in ruby" put the language Processing first, as "open source" did with
  a product called Source. The cost: "write infrastructure as code in python" no longer gets Python first.

The rules were shaped on these same development queries, so expect a little less elsewhere.

## Speed, 50 texts, 4 CPUs

| Model | p50 | p95 |
|---|---:|---:|
| Taught small model, INT8 | 275 ms | 394 ms |
| Qwen, CPU with AMX | 863 ms | 1,168 ms |
| Qwen, float32, no AMX or AVX512-BF16 | 3,200 ms | over the 1.5 s timeout |

## Limits

- The wide catalog was ranked by a Python copy of the Java code. The query reader gives the same
  product names in both on all 932 queries tried, and the first stage matched in the last round.
- The live catalog and service were not queried. Wikidata is an October 2026 copy, and
  Wikipedia page counts stand in for `quality_score`.
- The weight (.3) and the model were chosen on 130 other new queries and the 64 old ones.
  Validation has now been viewed many times and decides nothing any more.
- The test split was not scored. Its query texts were read once, to keep the training
  queries away from them.
- Discover with the taught model: train .0070 to .0358, validation .0000 to .0300. Qwen was not
  tried there.
- A learned mix with Wikidata's type of each product gained about .02 more in cross-validation.
  The pipeline does not store that type, so it was left out.

`queries.csv` has the new queries and their split, `draft_grades.csv` every non-zero draft
grade, and `hold_ndcg10.csv` the score of each held-back query.
