"""Embedding-centroid tech relevance classifier."""

from __future__ import annotations

from time import perf_counter
from typing import Sequence

from .cache import ensure_hf_cache_env


TECH_SEEDS: tuple[tuple[str, str], ...] = (
    ("Python", "Programming language, general-purpose."),
    ("React", "JavaScript library for building user interfaces."),
    ("Kubernetes", "Open-source container orchestration system."),
    ("PostgreSQL", "Open-source relational database management system."),
    ("Anthropic", "AI safety research company, creator of Claude."),
    ("Nvidia", "Technology company, designer of GPUs."),
    ("Databricks", "Enterprise software company."),
    ("HashiCorp", "Software company, creator of Terraform."),
)


def classify(
    candidates: Sequence[tuple[str, str, bool]],
    threshold: float = 0.55,
    model_name: str = "all-MiniLM-L6-v2",
) -> dict:
    """Classify candidates using cosine similarity to a known-tech centroid."""
    try:
        import numpy as np
        from sentence_transformers import SentenceTransformer
    except ImportError as exc:
        return _skipped(f"missing dependency: {exc.name or exc}")

    ensure_hf_cache_env()
    started = perf_counter()
    model = SentenceTransformer(model_name)
    seed_texts = [_entity_text(label, description) for label, description in TECH_SEEDS]
    candidate_texts = [
        _entity_text(label, description) for label, description, _ in candidates
    ]

    seed_vectors = model.encode(
        seed_texts, convert_to_numpy=True, normalize_embeddings=True
    )
    centroid = seed_vectors.mean(axis=0)
    centroid = centroid / np.linalg.norm(centroid)

    candidate_vectors = model.encode(
        candidate_texts, convert_to_numpy=True, normalize_embeddings=True
    )
    scores = candidate_vectors @ centroid
    elapsed_ms = (perf_counter() - started) * 1000

    results = []
    for (label, description, expected), score in zip(candidates, scores, strict=True):
        score_float = float(score)
        predicted = score_float >= threshold
        results.append(
            {
                "label": label,
                "description": description,
                "expected": expected,
                "predicted": predicted,
                "score": score_float,
                "correct": predicted == expected,
                "category": "embedding centroid",
                "reason": f"cosine similarity to known-tech centroid ({model_name})",
            }
        )

    return {
        "slug": "embedding",
        "name": "Emb centroid",
        "available": True,
        "warning": None,
        "threshold": threshold,
        "avg_latency_ms": elapsed_ms / len(candidates) if candidates else 0.0,
        "cost_usd": None,
        "results": results,
    }


def _entity_text(label: str, description: str) -> str:
    return f"{label}: {description}"


def _skipped(warning: str) -> dict:
    return {
        "slug": "embedding",
        "name": "Emb centroid",
        "available": False,
        "warning": warning,
        "threshold": None,
        "avg_latency_ms": None,
        "cost_usd": None,
        "results": [],
    }
