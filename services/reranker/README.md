# Optional BGE reranker

The gateway can send a text query and up to 50 candidate names to this
private CPU service. It tokenizes each query and name together and runs
one ONNX batch with the INT8 export of BAAI/bge-reranker-base. The model
returns one logit per input position. Higher scores come first, with ties
in first-stage order. The gateway retains the original IDs, scores and
explanations and hydrates the selected page.

## Run locally

From the repository root with Python 3.12 and a JDK 21 installation, run

```bash
export MODELS="$HOME/.cache/techpulse-rerank"
services/reranker/fetch-models.sh "$MODELS" --catalog
uv venv --python 3.12 /tmp/tp-reranker
source /tmp/tp-reranker/bin/activate
uv pip install -r services/reranker/requirements-dev.txt
export MODEL_DIR="$MODELS/bge" TOKENIZERS_PARALLELISM=false
uvicorn app:app --app-dir services/reranker --host 127.0.0.1 --port 8112
```

For inference alone, omit `--catalog` and use `requirements.txt`.
The downloader checks pinned digests. Weights stay outside Git. Keep
the unauthenticated endpoint on loopback or a restricted internal network.
The service only needs local files at runtime. It uses four ONNX threads
and admits one batch at a time per process. Additional calls return 503.

Set `TECHPULSE_RERANKER_URL=http://127.0.0.1:8112/v1/rerank` in the gateway
environment before starting it. Send either operation to `/graphql` to try it.

```graphql
query Search {
  searchTechnologies(query: "database", limit: 10, rerank: true) {
    totalCount
    items { technology { name } lexicalScore semanticScore rerankScore }
  }
}

query Discover {
  discoverTechnologies(input: {query: "AWS alternative", limit: 10, rerank: true}) {
    items { technology { name } rank score rerankScore }
  }
}
```

Both the URL and the per-request opt-in are required. A null
`rerankScore` indicates no second-stage score. Missing names, fewer than
two candidates, malformed replies, HTTP errors and timeouts preserve
the first-stage order within the fetched window. The gateway timeout is
`techpulse.reranker.timeout-ms` (1500 by default). A larger requested
window can affect Discover candidate generation even when scoring fails.

Queries must be nonblank and at most 512 characters. Limits must be 1–50.
Names are capped at 256 characters, and pairs are truncated at 128 tokens.
Exact name, ID or alias search results keep their first-stage order.
Discover bypasses the pass for shadow comparisons and non-active scorer
overrides. Omit `rerank` to keep the normal request path and pool size.

## Check the integration

With the model service running, activate the same Python environment and run

```bash
export MODEL_DIR="$HOME/.cache/techpulse-rerank/bge"
python -m pytest services/reranker pipeline/tests/test_benchmark_reranker.py
RERANKER_TEST_URL=http://127.0.0.1:8112/v1/rerank ./gradlew :services:gateway:test --tests '*CrossEncoderRerankerTest'
```

## Reproduce the paired benchmark

See the [recorded results](../../data/eval/20261227-0100/README.md) and
[split protocol](../../docs/eval/README.md). Use a fresh output directory.
Use train for iteration, val once for selection and test once at handoff.
Run each split separately on an otherwise idle host.

```bash
export MODELS="$HOME/.cache/techpulse-rerank"
out=$(mktemp -d)
split=train
python services/reranker/catalog_pool.py --model "$MODELS/minilm" --split "$split" --output "$out/pool.json"
./gradlew :services:entity-catalog:replaySearch --args="$out/pool.json $out/order.json"
python pipeline/src/benchmark_reranker.py --split "$split" --output "$out/discover"
python pipeline/src/benchmark_reranker.py --split "$split" --catalog "$out/order.json" --output "$out/catalog"
```

Discover uses the stored active ranking by default. Pass `--snapshot`
with an updated active.csv from the evaluation harness to measure a
different capture. The catalog diagnostic uses the curated seed corpus
and the real Java comparator. It replaces substring retrieval with a
fixed semantic pool for each query. Only the evaluation step reads labels.
The benchmark aborts on invalid scores to keep fallback responses out of
the comparison.
