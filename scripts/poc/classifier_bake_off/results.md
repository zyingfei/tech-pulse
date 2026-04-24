# Classifier bake-off results - 2026-04-24 07:33:49Z

| Candidate | Expected | Emb score | Emb ✓ | GLiNER score | GLiNER ✓ | LLM score | LLM ✓ |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Python | tech | 0.60 | ✓ | 0.99 | ✓ | - | - |
| React | tech | 0.52 | ✗ | 0.98 | ✓ | - | - |
| Kubernetes | tech | 0.51 | ✗ | 0.89 | ✓ | - | - |
| PostgreSQL | tech | 0.62 | ✓ | 0.97 | ✓ | - | - |
| Meta Platforms | tech | 0.36 | ✗ | 0.63 | ✓ | - | - |
| Apple Inc. | tech | 0.37 | ✗ | 0.93 | ✓ | - | - |
| Anthropic | tech | 0.49 | ✗ | 0.49 | ✗ | - | - |
| Nvidia | tech | 0.53 | ✗ | 0.95 | ✓ | - | - |
| Databricks | tech | 0.63 | ✓ | 0.83 | ✓ | - | - |
| HashiCorp | tech | 0.65 | ✓ | 0.87 | ✓ | - | - |
| Barack Obama | non | 0.05 | ✓ | 0.09 | ✓ | - | - |
| The Beatles | non | 0.06 | ✓ | 0.68 | ✗ | - | - |
| Tokyo | non | 0.12 | ✓ | 0.07 | ✓ | - | - |
| Banana | non | 0.09 | ✓ | 0.02 | ✓ | - | - |
| Shakespeare | non | 0.11 | ✓ | 0.74 | ✗ | - | - |
| Amazon River | non | 0.03 | ✓ | 0.07 | ✓ | - | - |
| Cristiano Ronaldo | non | 0.08 | ✓ | 0.65 | ✗ | - | - |
| Tesla Roadster | non | 0.15 | ✓ | 0.88 | ✗ | - | - |
| NASA | non | 0.45 | ✓ | 0.71 | ✗ | - | - |
| Pizza | non | 0.09 | ✓ | 0.12 | ✓ | - | - |
| Tesla | tech | 0.32 | ✗ | 0.91 | ✓ | - | - |
| Goldman Sachs | non | 0.35 | ✓ | 0.85 | ✗ | - | - |
| Discord | tech | 0.33 | ✗ | 0.78 | ✓ | - | - |
| Fitbit | tech | 0.32 | ✗ | 0.89 | ✓ | - | - |
| Stripe | tech | 0.33 | ✗ | 0.94 | ✓ | - | - |

## Run details
- Commit: `a3652821894135e23606aa40ee186fabd90f7441`
- Command: `uv run --with sentence-transformers --with gliner --with anthropic --with requests python -m scripts.poc.classifier_bake_off --approach=all --out=scripts/poc/classifier_bake_off/results.md`
- Python/dependencies resolved by `uv`: Python 3.14.3; `sentence-transformers` 5.4.1; `numpy` 2.4.4; `gliner` 0.2.26; `anthropic` 0.97.0; `requests` 2.33.1; `torch` 2.11.0; `transformers` 5.1.0.
- Models: embedding used `sentence-transformers/all-MiniLM-L6-v2`; GLiNER used local `urchade/gliner_small`; no `NER_SIDECAR_URL` was set.
- Credentials/env: `ANTHROPIC_API_KEY` was unset, so the LLM approach was skipped; Hugging Face downloads ran unauthenticated.

## Summary
- **Emb centroid**: 15/25 correct (60%). Avg latency: 3688 ms.
- **GLiNER**: 18/25 correct (72%). Avg latency: 7739 ms.
- **LLM**: skipped (ANTHROPIC_API_KEY not set; skipping LLM approach).

## Approach reports

### Emb centroid
Threshold: 0.55; avg latency: 3688 ms; cost: n/a
| Candidate | Expected | Score | Predicted | ✓ | Category | Reason |
| --- | --- | --- | --- | --- | --- | --- |
| Python | tech | 0.60 | tech | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| React | tech | 0.52 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Kubernetes | tech | 0.51 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| PostgreSQL | tech | 0.62 | tech | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Meta Platforms | tech | 0.36 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Apple Inc. | tech | 0.37 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Anthropic | tech | 0.49 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Nvidia | tech | 0.53 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Databricks | tech | 0.63 | tech | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| HashiCorp | tech | 0.65 | tech | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Barack Obama | non | 0.05 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| The Beatles | non | 0.06 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Tokyo | non | 0.12 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Banana | non | 0.09 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Shakespeare | non | 0.11 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Amazon River | non | 0.03 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Cristiano Ronaldo | non | 0.08 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Tesla Roadster | non | 0.15 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| NASA | non | 0.45 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Pizza | non | 0.09 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Tesla | tech | 0.32 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Goldman Sachs | non | 0.35 | non | ✓ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Discord | tech | 0.33 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Fitbit | tech | 0.32 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |
| Stripe | tech | 0.33 | non | ✗ | embedding centroid | cosine similarity to known-tech centroid (all-MiniLM-L6-v2) |

### GLiNER
Threshold: 0.50; avg latency: 7739 ms; cost: n/a
| Candidate | Expected | Score | Predicted | ✓ | Category | Reason |
| --- | --- | --- | --- | --- | --- | --- |
| Python | tech | 0.99 | tech | ✓ | programming language | top GLiNER label: programming language |
| React | tech | 0.98 | tech | ✓ | programming language | top GLiNER label: programming language |
| Kubernetes | tech | 0.89 | tech | ✓ | cloud platform | top GLiNER label: cloud platform |
| PostgreSQL | tech | 0.97 | tech | ✓ | database | top GLiNER label: database |
| Meta Platforms | tech | 0.63 | tech | ✓ | tech company | top GLiNER label: tech company |
| Apple Inc. | tech | 0.93 | tech | ✓ | tech company | top GLiNER label: tech company |
| Anthropic | tech | 0.49 | non | ✗ | tech company | top GLiNER label: tech company |
| Nvidia | tech | 0.95 | tech | ✓ | tech company | top GLiNER label: tech company |
| Databricks | tech | 0.83 | tech | ✓ | tech company | top GLiNER label: tech company |
| HashiCorp | tech | 0.87 | tech | ✓ | tech company | top GLiNER label: tech company |
| Barack Obama | non | 0.09 | non | ✓ | tech company | top GLiNER label: tech company |
| The Beatles | non | 0.68 | tech | ✗ | programming language | top GLiNER label: programming language |
| Tokyo | non | 0.07 | non | ✓ | tech company | top GLiNER label: tech company |
| Banana | non | 0.02 | non | ✓ | hardware vendor | top GLiNER label: hardware vendor |
| Shakespeare | non | 0.74 | tech | ✗ | programming language | top GLiNER label: programming language |
| Amazon River | non | 0.07 | non | ✓ | hardware vendor | top GLiNER label: hardware vendor |
| Cristiano Ronaldo | non | 0.65 | tech | ✗ | programming language | top GLiNER label: programming language |
| Tesla Roadster | non | 0.88 | tech | ✗ | tech company | top GLiNER label: tech company |
| NASA | non | 0.71 | tech | ✗ | tech company | top GLiNER label: tech company |
| Pizza | non | 0.12 | non | ✓ | programming language | top GLiNER label: programming language |
| Tesla | tech | 0.91 | tech | ✓ | tech company | top GLiNER label: tech company |
| Goldman Sachs | non | 0.85 | tech | ✗ | tech company | top GLiNER label: tech company |
| Discord | tech | 0.78 | tech | ✓ | cloud platform | top GLiNER label: cloud platform |
| Fitbit | tech | 0.89 | tech | ✓ | hardware vendor | top GLiNER label: hardware vendor |
| Stripe | tech | 0.94 | tech | ✓ | tech company | top GLiNER label: tech company |

### LLM
Skipped: ANTHROPIC_API_KEY not set; skipping LLM approach
