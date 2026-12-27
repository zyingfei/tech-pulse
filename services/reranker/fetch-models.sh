#!/usr/bin/env bash
# Pin and verify both parts of the BGE cross-encoder. MiniLM is for the offline pool only.
set -euo pipefail
dest=${1:?usage: fetch-models.sh DIRECTORY [--catalog]}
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
fetch bge/model.onnx dd98f3e67837d23210a6b7550c08cced4f61845b940ac45be3565840a10f3244 \
  Xenova/bge-reranker-base/resolve/280bcc27a84e0b898c251e06fddb25171bd9b101/onnx/model_quantized.onnx
fetch bge/tokenizer.json 9eb652ac4e40cc093272bbbe0f55d521cf67570060227109b5cdc20945a4489e \
  BAAI/bge-reranker-base/resolve/2cfc18c9415c912f9d8155881c133215df768a70/tokenizer.json
if [[ ${2:-} == --catalog ]]; then
  revision=1110a243fdf4706b3f48f1d95db1a4f5529b4d41
  fetch minilm/model.onnx 6fd5d72fe4589f189f8ebc006442dbb529bb7ce38f8082112682524616046452 \
    "sentence-transformers/all-MiniLM-L6-v2/resolve/$revision/onnx/model.onnx"
  fetch minilm/tokenizer.json be50c3628f2bf5bb5e3a7f17b1f74611b2561a3a27eeab05e5aa30f411572037 \
    "sentence-transformers/all-MiniLM-L6-v2/resolve/$revision/tokenizer.json"
fi
