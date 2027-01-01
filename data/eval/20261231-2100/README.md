# Semantic Search path and blended reranker

**Keep the reranker opt-in.** On the same 50 candidates the new order beats
today's, and the cross-encoder no longer hurts. The query rules and the model each give about half of the gain, and
neither half alone is distinguishable from zero yet. The test split was not touched.

## Same candidates, paired

Whole-name judgments, as in the [BGE report](../20261227-0100/README.md),
on its 50-candidate curated pools. "Rules" is the new first stage without
a model. Intervals are paired bootstrap 95% (10,000 resamples, seed 42).

| Split | Today | #157 as is | Rules | Rules + model |
|---|---:|---:|---:|---:|
| Train (48) NDCG@10 | .2393 | .1790 | .2447 | .2609 |
| Validation (16) NDCG@10 | .2944 | .1878 | .3368 | .3419 |
| Validation (16) MRR | .3964 | .2818 | .4844 | .4792 |
| **Both (64) NDCG@10** | **.2531** | .1812 | .2677 | **.2811** |

| Both splits, NDCG@10 | Difference | Queries |
|---|---:|---|
| Rules + model vs today | +.0281 [+.0011, +.0562] | 13 up, 5 down |
| Rules vs today | +.0146 [−.0036, +.0348] | 11 up, 6 down |
| Model's own share | +.0134 [−.0067, +.0336] | 11 up, 5 down |

Train was used to choose the weights and the model, so these
intervals are optimistic. On validation alone the gain over
today is +.0474 [−.0066, +.1237], 3 up and 1 down. It clears the repository's +.01 gate
on NDCG@5 and MRR.

"Alternative" queries gained most: .154 to .225 on both splits. #157 as
is scored .040 there.

## What changed

- **Search answers sentences.** Substring lookup needs a name, alias or
  description that contains the whole query. In an offline copy of the
  pipeline's catalog, 0 of the 64 queries matched anything, so there was
  nothing to rerank. With `rerank: true`, such queries now use the stored
  embeddings. Other callers still get no match: the browser companion looks
  up page titles this way and would otherwise see false mentions.
- **The named product is the anchor.** In "X alternative", X is removed
  from the results, and candidates close to X gain.
- **The reranker gets a question it can answer.** It sees what X does, not
  "X alternative", and it reads `name: description`.
- **It nudges instead of deciding.** Standardized logits are added with
  weight 0.1.
- **mxbai-rerank-xsmall-v1 INT8 replaces BGE.** On train it gave the largest
  blended gain of six models: bge-reranker-base, jina-reranker-v1-turbo,
  ms-marco-MiniLM-L6, mxbai-rerank-base and gte-reranker-modernbert-base were
  the others.

## Where answers are lost

Of 274 expected answers in train and validation, 213 are not in the
curated catalog, 1 was not in the pool, 12 were ranked below ten and 6 are
name variants that whole-name scoring misses. Reranking can only reach
the 12.

Rebuilding the pipeline's Wikidata categories raised coverage from 60 to
155 (counting aliases). With that catalog the same recipe went from .248
to .330 on train (NDCG@10, aliases counted), but validation moved only from
.305 to .315 and NDCG@5 fell. That variant
was the one picked in advance, and it did **not** pass.

## Limits

- Wikidata was read from an October 2026 copy on Hugging Face. Wikipedia
  page counts stood in for the live `quality_score`. The live catalog was
  not queried.
- The curated pools give every entity quality .85, so they do not test the
  quality weight.
- Single-word and substring searches with `rerank: true` now also blend. No labelled query
  covers them.
- The pgvector query is unchanged, but its IVFFlat index may return fewer
  than the 200 neighbours asked for. That was not measured.
- Discover still ignores the query text when it gathers candidates. On the
  April capture the new model moved train NDCG@10 from .0070 to .0306 and
  validation from .0000 to .0300, each from very few queries.
- Rerank latency over HTTP was 309 ms p50 and 410 ms p95 on train, on a
  shared 4-CPU host. It is not comparable to the BGE report's host.

CSV and JSON files hold the per-query logits and split summaries.
[Reproduction steps](../../../services/reranker/README.md).
