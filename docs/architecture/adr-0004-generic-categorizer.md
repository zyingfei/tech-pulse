# ADR 0004: Generic technology categorizer

- **Status:** proposed
- **Date:** 2026-04-24

## Context

POC-1 showed that adding 37 hand-curated technology brands to the entity catalog made Meta Platforms, Apple Inc., and PyTorch anchor pages produce pageEntities where they previously returned empty results. That validates the catalog path, but it does not scale beyond the curated seed list.

We need an automated "is this technology-related?" gate that can expand coverage while staying observable through catalog data and pipeline artifacts. The implementation path must not use online LLMs in ingest, ranking, or inference. Track D therefore compares only two local candidates: an embedding-centroid classifier using `sentence-transformers/all-MiniLM-L6-v2`, and GLiNER zero-shot classification using local `urchade/gliner_small` weights.

## Options Considered

Bake-off command:

```bash
uv run python -m scripts.poc.classifier_bake_off --approach=all \
    --out=scripts/poc/classifier_bake_off/results.md
```

Summary from `scripts/poc/classifier_bake_off/results.md`:

| Approach | Accuracy | Avg latency | Notes |
| --- | ---: | ---: | --- |
| Embedding centroid | 15/25 (60%) | 20 ms/candidate | Fast and dependency-light, but missed many tech companies and borderline product/company entities. |
| GLiNER zero-shot | 18/25 (72%) | 325 ms/candidate | Slower on CPU, but stronger cold-start behavior and category labels without hand-tuned seed expansion. |

## Decision

Use **GLiNER zero-shot** as the generic categorizer POC winner.

GLiNER won the bake-off on accuracy and robustness: 18/25 correct versus 15/25 for the embedding centroid. The embedding approach was fast, but its known-tech centroid under-classified exactly the expansion cases this track is meant to address: Meta Platforms, Apple Inc., Nvidia, Tesla, Discord, Fitbit, and Stripe all landed below the default threshold. Improving that path would require growing and tuning the bootstrap corpus, which reintroduces the hand-curation burden this work is intended to reduce.

GLiNER is slower, but the latency tradeoff is acceptable for an offline ingest gate and can be improved by keeping the model warm if it is later productionized. It also emits a top label such as `programming language`, `database`, `tech company`, or `hardware vendor`, which is easier to audit in catalog-observable pipeline output than a raw centroid similarity alone. The false positives in this fixture set are real and need threshold/label calibration, but the model starts from a broader semantic prior than the centroid.

## Consequences

The ingest pipeline can add a local GLiNER-backed gate before admitting broader Wikidata candidates into the catalog, while preserving deterministic local execution and avoiding vendor API calls. This ADR does not productionize that gate; it only picks the classifier to use in the next implementation track.

The decision unblocks a broader Wikidata pull and an automated "is this tech?" filter for candidate entities. The pipeline should persist classifier score, top label, model version, and threshold in artifacts or staging output so catalog changes remain explainable and reviewable.

This does not solve gateway-side long-tail junk such as ambiguous surface forms like "Make" or "Org". Those are span extraction, aliasing, and page-context disambiguation issues, not generic entity-candidate classification issues.

## Non-Goals

LLM-based classification is out of scope for this decision. Online LLMs must not be used in ingest, ranking, or inference for this categorizer path.
