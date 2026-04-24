# POC-2 classifier bake-off

Dev-loop comparison for three tech-relevance classifiers:

- `embedding`: sentence-transformers `all-MiniLM-L6-v2`, cosine similarity to a known-tech centroid.
- `gliner`: `NER_SIDECAR_URL` `/ner` endpoint when configured, otherwise local `urchade/gliner_small`.
- `llm`: Anthropic `claude-haiku-4-5` via the `anthropic` Python SDK.

Run from the repo root:

```bash
uv run python -m scripts.poc.classifier_bake_off --approach=all --out=scripts/poc/classifier_bake_off/results.md
```

Cold-start dependency checks:

```bash
uv run python -c "import sentence_transformers, numpy"
uv run python -c "import anthropic" || echo "(anthropic missing - approach #3 will skip)"
uv run python -c "from gliner import GLiNER" || echo "(gliner missing - approach #2 will skip or use sidecar)"
uv run python -m scripts.poc.classifier_bake_off --approach=embedding --limit=5
```

Defaults:

- `--emb-threshold=0.55`
- `--gliner-threshold=0.50`
- `--llm-threshold=0.50`
- `--out=scripts/poc/classifier_bake_off/results.md`

Optional environment:

- `NER_SIDECAR_URL`: base URL for the NER sidecar. The runner posts to `${NER_SIDECAR_URL}/ner` with `{"text": ..., "labels": [...]}`. If the sidecar fails, the runner falls back to local GLiNER.
- `ANTHROPIC_API_KEY`: enables the LLM approach. If unset, the approach is skipped.
- `ANTHROPIC_INPUT_USD_PER_1M` and `ANTHROPIC_OUTPUT_USD_PER_1M`: override the report's cost estimate rates. Defaults are `$1.00` and `$5.00` per million tokens.

Missing optional dependencies or credentials do not fail the bake-off. The CLI prints a warning and still writes a partial markdown report.

