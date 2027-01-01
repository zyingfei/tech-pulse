# Optional reranker

The gateway can send a question and up to 50 candidate texts to this
private CPU service. It tokenizes each pair together and runs one ONNX
batch with the INT8 export of mixedbread-ai/mxbai-rerank-xsmall-v1
(Apache-2.0). The model returns one logit per input position.

**Search** with `rerank: true` answers a sentence from the stored embeddings
when no name, alias or description contains it. Then it blends. Each candidate is sent as `name: description`. The
logits are standardized per query and added to the first-stage score with
weight 0.1, so the model settles close calls and a clear first-stage lead
stays. For a query such as "X alternative", the catalog returns
`rerank_query`, which is what X does plus the remaining words. A reranker
scores whether a text fits the question, so asking for "X alternative"
puts X and its add-ons first.

**Discover** still orders names by the model alone.

The gateway retains the original IDs, scores and explanations and hydrates
the selected page.

## Run locally

From the repository root with Python 3.12 and a JDK 21 installation, run

```bash
export MODELS="$HOME/.cache/techpulse-rerank"
services/reranker/fetch-models.sh "$MODELS" --catalog
uv venv --python 3.12 /tmp/tp-reranker
source /tmp/tp-reranker/bin/activate
uv pip install -r services/reranker/requirements-dev.txt
export MODEL_DIR="$MODELS/reranker" TOKENIZERS_PARALLELISM=false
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
Texts are cut or capped at 256 characters, and pairs are truncated at 128 tokens.
Exact name, ID or alias search results keep their first-stage order.
Discover bypasses the pass for shadow comparisons and non-active scorer
overrides. Omit `rerank` to keep the normal request path and pool size.

## Check the integration

With the model service running, activate the same Python environment and run

```bash
export MODEL_DIR="$HOME/.cache/techpulse-rerank/reranker"
python -m pytest services/reranker pipeline/tests/test_benchmark_reranker.py
RERANKER_TEST_URL=http://127.0.0.1:8112/v1/rerank ./gradlew :services:gateway:test --tests '*CrossEncoderRerankerTest'
```

## Reproduce the paired benchmark

See the [blend results](../../data/eval/20261231-2100/README.md), the
[earlier BGE results](../../data/eval/20261227-0100/README.md) and the
[split protocol](../../docs/eval/README.md). Use a fresh output directory.
Use train for iteration, val once for selection and test once at handoff.
Run each split separately on an otherwise idle host.

```bash
export MODELS="$HOME/.cache/techpulse-rerank"
out=$(mktemp -d)
split=train
python services/reranker/catalog_pool.py --model "$MODELS/minilm" --split "$split" --output "$out/pool.json"
# "semantic" replays the path Search takes when substring lookup finds nothing. Omit it for the old order.
./gradlew :services:entity-catalog:replaySearch --args="$out/pool.json $out/order.json semantic"
python pipeline/src/benchmark_reranker.py --split "$split" --catalog "$out/order.json" --output "$out/catalog"
python pipeline/src/benchmark_reranker.py --split "$split" --output "$out/discover"
```

Discover uses the stored active ranking by default. Pass `--snapshot`
with an updated active.csv from the evaluation harness to measure a
different capture. The catalog diagnostic uses the curated seed corpus
and the real Java ranker. It replaces database retrieval with a fixed
semantic pool for each query. Only the evaluation step reads labels.
The benchmark aborts on invalid scores to keep fallback responses out of
the comparison. To repeat the BGE run, check out the commit that added it.
