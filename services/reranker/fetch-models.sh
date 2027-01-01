#!/usr/bin/env bash
# Pin and verify model files. Default: Qwen3-Reranker-0.6B (Apache-2.0, 1.2 GB), which follows an instruction.
# --small adds the mxbai-rerank-xsmall-v1 cross-encoder (Apache-2.0, 87 MB) for hosts that are too slow for it.
# --catalog adds MiniLM for the offline pool only.
set -euo pipefail
dest=${1:?usage: fetch-models.sh DIRECTORY [--small] [--catalog]}
shift
wanted=" $* "
fetch() {
  local file="$dest/$1" digest="$2" path="$3"
  mkdir -p "$(dirname "$file")"
  if [[ -f "$file" ]] && echo "$digest  $file" | sha256sum --check --status; then
    return
  fi
  curl --fail --location --retry 2 --silent --show-error "https://huggingface.co/$path" -o "$file.part"
  echo "$digest  $file.part" | sha256sum --check
  mv -f "$file.part" "$file"
}
revision=e61197ed45024b0ed8a2d74b80b4d909f1255473
fetch instruct/model.safetensors 27cd75a405b9c1b46b59abfd88aaa209e6fed2a1972cde9b70e7659537c5e65b \
  "Qwen/Qwen3-Reranker-0.6B/resolve/$revision/model.safetensors"
fetch instruct/config.json d479c427a9ca5295218063d4f9aca4f297ab4ac27487cca7af42c84643d51ef0 \
  "Qwen/Qwen3-Reranker-0.6B/resolve/$revision/config.json"
fetch instruct/tokenizer.json aeb13307a71acd8fe81861d94ad54ab689df773318809eed3cbe794b4492dae4 \
  "Qwen/Qwen3-Reranker-0.6B/resolve/$revision/tokenizer.json"
if [[ $wanted == *" --small "* ]]; then
  revision=b5c6e9da73abc3711f593f705371cdbe9e0fe422
  fetch reranker/model.onnx 15ef19a6de90be7d52b627f2c784107bd806e64826450f41fb75fa4f0179ab30 \
    "mixedbread-ai/mxbai-rerank-xsmall-v1/resolve/$revision/onnx/model_quantized.onnx"
  fetch reranker/tokenizer.json 305674b4d785287feecfb5f73f24aa75e9b57c87c579cfe24fbd207987d4b4c4 \
    "mixedbread-ai/mxbai-rerank-xsmall-v1/resolve/$revision/tokenizer.json"
fi
if [[ $wanted == *" --catalog "* ]]; then
  revision=1110a243fdf4706b3f48f1d95db1a4f5529b4d41
  fetch minilm/model.onnx 6fd5d72fe4589f189f8ebc006442dbb529bb7ce38f8082112682524616046452 \
    "sentence-transformers/all-MiniLM-L6-v2/resolve/$revision/onnx/model.onnx"
  fetch minilm/tokenizer.json be50c3628f2bf5bb5e3a7f17b1f74611b2561a3a27eeab05e5aa30f411572037 \
    "sentence-transformers/all-MiniLM-L6-v2/resolve/$revision/tokenizer.json"
fi
