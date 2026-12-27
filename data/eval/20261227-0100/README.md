# BGE cross-encoder evaluation

**Keep the current ranking as the default.** On the 16 held-out queries
the 50-candidate catalog comparison lost relevance and added 1.18 s at p95.
The saved Discover replay improved on just one query. Neither comparison
cleared the validation threshold with whole-name judgments.

## Paired results

Each cell shows the existing order → BGE order on exactly the same candidates.
Coverage counts queries where the pool contained at least one whole-name
match with relevance ≥3. All queries contribute to the means, including zeros.

| Pool and split | Coverage | NDCG@5 | NDCG@10 | MRR | Recall@10 | Added p95 |
|---|---:|---:|---:|---:|---:|---:|
| Catalog train | 29/48 | .2296 → .1685 | .2393 → .1790 | .3857 → .2317 | .2268 → .1867 | 816 ms |
| Catalog validation | 9/16 | .2836 → .1897 | .2944 → .1878 | .3964 → .2818 | .2964 → .1797 | 1,182 ms |
| **Catalog test** | **10/16** | .2347 → .2049 | **.2433 → .2256** | **.3318 → .2473** | .2573 → .2313 | 1,179 ms |
| Discover train | 6/48 | .0038 → .0148 | .0070 → .0227 | .0152 → .0325 | .0101 → .0257 | 362 ms |
| Discover validation | 1/16 | .0000 → .0000 | .0000 → .0000 | .0031 → .0033 | .0000 → .0000 | 455 ms |
| **Discover test** | **1/16** | .0000 → .0261 | **.0042 → .0261** | **.0063 → .0625** | .0156 → .0313 | 670 ms |

- **Catalog** had two NDCG@10 wins, four losses and ten ties on test.
  For “service mesh for observability,” Istio fell from first to eighth.
  For “SQL database like Postgres,” MySQL fell from second to outside the top ten.
- **Discover** had one win and 15 ties. For “SQL database like Postgres,”
  Microsoft SQL Server moved from tenth to first and MariaDB entered at fifth.
  Improving first-stage coverage is the higher priority here.
- The small sample leaves substantial uncertainty. Paired bootstrap 95%
  intervals for the test NDCG@10 difference were [−.0893, +.0539] for
  catalog and [.0000, +.0658] for Discover. These are the nearest-rank
  percentiles of 10,000 means resampled with replacement over the 16 query
  differences, using Python random.Random(42) per pool.

## What was measured

- **Catalog** uses the current Java `CatalogServiceImpl.searchEntities`
  comparator from main at `0fda241` with its lexical, semantic and quality
  weights of .6, .3 and .1. The offline driver replaces JDBC substring
  filtering with a fixed 50-item pool to isolate ordering. It takes the 50
  nearest of [100 curated technologies](../../seeds/curated_technologies.yaml)
  by query cosine similarity using all-MiniLM-L6-v2 on name and description.
  It supplies aliases, curated quality .85 and in-memory seed cosine scores.
  This is a controlled ranking experiment. Production retrieval, traffic and
  network overhead can differ.
- **Discover** uses [the active order captured on April 22](../20260422-0744/active.csv)
  without adding candidates. The capture has 3–20 results per query, 1,482
  pairs across all 80 queries. It does not establish the current live
  deployment's performance. The capture lacks per-request latency.
- **Reranker** uses the pinned INT8 ONNX export of BAAI/bge-reranker-base.
  It jointly encodes the query and canonical name, sorts descending by raw
  logit, and retains first-stage order for ties. The scored window is up
  to 50 and the top-ten metrics use its first ten results. The model never
  receives labels, negative lists or expected entities. The configuration
  was fixed before validation. The locked test split was scored once per pool.
- **Judgments** come from the unchanged [graded labels](../ground_truth.csv)
  and [splits](../queries.csv). Whole-name scoring strips whitespace and
  case-folds. Duplicate hits receive credit once. NDCG uses exponential gain
  and all expected entities for the ideal ranking. MRR uses the full pool
  at relevance ≥3. Recall@10 uses relevance ≥4. Missing judgments and name
  variants can undercount useful hits.
- The JSON also reports the repository's substring scorer under `legacy`.
  It can reward “C” for “Cloud” and other partial matches. Its Discover
  validation and test scores clear the +.01 NDCG@5 and MRR gate, while
  whole-name validation fails. The catalog fails both versions.
- **Latency** measures one warm sequential loopback HTTP request per query,
  including tokenization, inference and sorting, on a shared Intel Xeon
  Platinum 8573C host with a four-CPU quota. Catalog test p95 was 9.54 ms
  for the in-memory Java ranker alone and 1,181 ms for the sum of paired
  Java and HTTP times. Pool construction, cold start, database calls and
  GraphQL hydration are excluded. With 16 queries, nearest-rank p95 is the
  maximum. Use these measurements as local diagnostics.

[Reproduction steps](../../../services/reranker/README.md) include model
digests and commands. The [catalog](catalog/) and [Discover](discover/)
CSVs store per-query timings and raw logits aligned to first-stage rank.
The catalog CSV includes its original candidate order. Discover uses the
linked active snapshot sorted by rank. The sibling JSON files contain
split summaries and gate outcomes.
