# Local-only classifier bake-off

Local-only bake-off. LLM approaches are explicitly out of scope per the project's
architecture constraint (no online LLMs in ingest/ranking/inference).

Dev-loop comparison for two tech-relevance classifiers:

- `embedding`: sentence-transformers `all-MiniLM-L6-v2`, cosine similarity to a known-tech centroid.
- `gliner`: local GLiNER zero-shot classification via `urchade/gliner_small`.

Install optional classifier dependencies from the pipeline project:

```bash
cd pipeline
uv pip install sentence-transformers gliner
```

Run from the repo root:

```bash
uv run python -m scripts.poc.classifier_bake_off --approach=all --out=scripts/poc/classifier_bake_off/results.md
```

Cold-start dependency checks:

```bash
uv run python -c "import sentence_transformers, numpy"
uv run python -c "from gliner import GLiNER"
uv run python -m scripts.poc.classifier_bake_off --approach=embedding --limit=5
```

Defaults:

- `--emb-threshold=0.55`
- `--gliner-threshold=0.50`
- `--out=scripts/poc/classifier_bake_off/results.md`

Cache environment:

- `HF_HOME`: Hugging Face model cache root. If unset, the runner derives it from
  `TECHPULSE_CACHE_ROOT` or falls back to `.cache/huggingface`.
- `TECHPULSE_CACHE_ROOT`: shared project cache root used to derive `HF_HOME`.

Missing optional dependencies do not fail the bake-off. The CLI prints a warning
and still writes a partial markdown report.
