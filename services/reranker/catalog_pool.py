"""Controlled 50-way diagnostic, independent of judgments and the saved Discover pools."""

import argparse
import csv
import json
import re
from pathlib import Path

import numpy as np
import onnxruntime as ort
import yaml
from tokenizers import Tokenizer

ROOT = Path(__file__).resolve().parents[2]


def embed(directory, texts):
    """Mean-pool and normalize all-MiniLM-L6-v2 like the catalog embedding job."""
    tokenizer = Tokenizer.from_file(str(directory / "tokenizer.json"))
    tokenizer.enable_padding()
    tokenizer.enable_truncation(max_length=256)
    enc = tokenizer.encode_batch(texts)
    ids = np.asarray([e.ids for e in enc], dtype=np.int64)
    mask = np.asarray([e.attention_mask for e in enc], dtype=np.int64)
    session = ort.InferenceSession(
        str(directory / "model.onnx"), providers=["CPUExecutionProvider"]
    )
    tokens = session.run(
        None,
        {
            "input_ids": ids,
            "attention_mask": mask,
            "token_type_ids": np.zeros_like(ids),
        },
    )[0]
    pooled = (tokens * mask[:, :, None]).sum(axis=1)
    return pooled / np.linalg.norm(pooled, axis=1, keepdims=True)


def build(model, split):
    with (ROOT / "data/eval/queries.csv").open() as f:
        queries = [r["query"] for r in csv.DictReader(f) if r["split"] == split]
    seeds = yaml.safe_load((ROOT / "data/seeds/curated_technologies.yaml").read_text())[
        "technologies"
    ]
    texts = [f"{s['canonical_name']}: {s['description']}" for s in seeds]
    vectors = embed(model, texts + queries)
    catalog = []
    for seed, vector in zip(seeds, vectors):
        name = seed["canonical_name"]
        slug = re.sub(
            "[^a-z0-9]+",
            "-",
            name.lower().replace("+", " plus ").replace("#", " sharp "),
        ).strip("-")
        catalog.append(
            {
                "name": name,
                "id": slug,
                "aliases": seed["aliases"],
                "description": seed["description"],
                "embedding": vector.tolist(),
            }
        )
    assert len({c["id"] for c in catalog}) == len(seeds)
    for query, vector in zip(queries, vectors[len(seeds) :]):
        indices = np.argsort(-(vectors[: len(seeds)] @ vector), kind="stable")[:50]
        yield {
            "query": query,
            "embedding": vector.tolist(),
            "candidates": [catalog[i] for i in indices],
        }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--split", choices=("train", "val", "test"), default="train")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(list(build(args.model, args.split))))
