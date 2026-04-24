# ADR: Generic technology categorizer POC winner

- **Status:** proposed
- **Date:** 2026-04-24
- **Context:** POC-2 compared three generic tech-relevance classifiers over 25 labeled fixtures: an embedding centroid using `sentence-transformers/all-MiniLM-L6-v2`, local GLiNER using `urchade/gliner_small` when no NER sidecar is configured, and Anthropic Claude Haiku via the `anthropic` SDK. The live LLM path could not be evaluated in this run because `ANTHROPIC_API_KEY` was unset.

## Decision

Use **GLiNER** as the winning approach for the generic categorizer POC, preferably behind the existing NER sidecar shape rather than loading the model inline per request. This is a POC recommendation only; do not productionize from this bake-off alone.

## Evidence

The bake-off was run from commit `a3652821894135e23606aa40ee186fabd90f7441` with:

```bash
uv run --with sentence-transformers --with gliner --with anthropic --with requests python -m scripts.poc.classifier_bake_off --approach=all --out=scripts/poc/classifier_bake_off/results.md
```

Resolved runtime:

| Requirement | Version / setting |
| --- | --- |
| Python | 3.14.3 |
| `sentence-transformers` | 5.4.1 |
| `numpy` | 2.4.4 |
| `gliner` | 0.2.26 |
| `anthropic` | 0.97.0 |
| `requests` | 2.33.1 |
| `torch` | 2.11.0 |
| `transformers` | 5.1.0 |
| `NER_SIDECAR_URL` | unset; local GLiNER fallback used |
| `ANTHROPIC_API_KEY` | unset; LLM approach skipped |

Results:

| Approach | Accuracy | Avg latency | Direct API cost | Notes |
| --- | ---: | ---: | ---: | --- |
| Embedding centroid | 15/25, 60% | 3688 ms | n/a | Faster than GLiNER in this cold local run, but missed many tech companies and borderline tech entities. |
| GLiNER | 18/25, 72% | 7739 ms | n/a | Best runnable accuracy and strong category labels; false positives remain on some people/brands/non-tech organizations. |
| LLM | not evaluated | n/a | n/a | Blocked by missing `ANTHROPIC_API_KEY`, so no accuracy, latency, or cost was measured. |

The recorded latencies include cold local model load/download behavior from the POC harness. They should not be treated as production warm-path latency.

## Why GLiNER

- It produced the best available accuracy: 72% versus 60% for the embedding centroid.
- It identified specific technology categories (`programming language`, `database`, `tech company`, `hardware vendor`, etc.) rather than only returning a similarity score.
- It has no per-request vendor API cost in the local/sidecar path, unlike the LLM approach.
- Its latency problem is operationally addressable by keeping the model warm in the NER sidecar. The embedding centroid's misses are model/feature-quality issues that would require threshold tuning, more seeds, or a different classifier.

## Alternatives Considered

- **Embedding centroid:** rejected as the winner because it under-classified tech companies and borderline product/company entities such as Meta Platforms, Apple Inc., Anthropic, Nvidia, Tesla, Discord, Fitbit, and Stripe. It remains useful as a cheap secondary signal or prefilter.
- **LLM classifier:** deferred. The harness is present and the `anthropic` dependency installs, but `ANTHROPIC_API_KEY` was unavailable. A fair decision involving LLM quality, latency, and token cost needs a live-key rerun.
- **NER sidecar endpoint:** not evaluated because `NER_SIDECAR_URL` was unset. The sidecar shape is still the preferred serving boundary for GLiNER if this POC moves forward.

## Consequences

**Positive:**
- Picks the highest-accuracy runnable option from the bake-off.
- Keeps direct classification cost at zero dollars per API call in the local model path.
- Aligns with the existing NER sidecar direction instead of introducing a new production service shape.

**Negative:**
- GLiNER's cold local latency is materially slower than the embedding centroid.
- The current label set overfires on some non-tech entities, so threshold and label calibration are required before production use.
- The LLM option remains unknown until a live-key run captures real accuracy, latency, and token cost.

## Follow-up Before Production

- Rerun the LLM approach with `ANTHROPIC_API_KEY` and record measured token cost.
- Rerun GLiNER through a warm `NER_SIDECAR_URL` endpoint to measure serving-path latency.
- Calibrate GLiNER labels/thresholds against a larger fixture set with company/product/person/place negatives.
