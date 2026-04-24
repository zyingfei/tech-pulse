"""Local GLiNER tech relevance classifier."""

from __future__ import annotations

from time import perf_counter
from typing import Any, Sequence

from .cache import ensure_hf_cache_env


LABELS: list[str] = [
    "software tool",
    "programming language",
    "cloud platform",
    "database",
    "tech company",
    "hardware vendor",
    "ai research lab",
]


def classify(
    candidates: Sequence[tuple[str, str, bool]],
    threshold: float = 0.50,
    model_name: str = "urchade/gliner_small",
) -> dict:
    """Classify candidates via local GLiNER zero-shot labels."""
    try:
        from gliner import GLiNER
    except ImportError as exc:
        return _skipped(f"missing dependency: {exc.name or exc}", threshold)

    ensure_hf_cache_env()
    started = perf_counter()
    model = GLiNER.from_pretrained(model_name)
    results = []
    for label, description, expected in candidates:
        top_label, score = _top_local_prediction(
            model, _entity_text(label, description), threshold=0.0
        )
        predicted = score > threshold
        results.append(
            {
                "label": label,
                "description": description,
                "expected": expected,
                "predicted": predicted,
                "score": score,
                "correct": predicted == expected,
                "category": top_label or "none",
                "reason": f"top GLiNER label: {top_label or 'none'}",
            }
        )

    elapsed_ms = (perf_counter() - started) * 1000
    return {
        "slug": "gliner",
        "name": "GLiNER",
        "available": True,
        "warning": None,
        "threshold": threshold,
        "avg_latency_ms": elapsed_ms / len(candidates) if candidates else 0.0,
        "cost_usd": None,
        "results": results,
    }


def _top_local_prediction(model: Any, text: str, threshold: float) -> tuple[str | None, float]:
    entities = model.predict_entities(text, LABELS, threshold=threshold)
    return _top_prediction_from_entities(entities)


def _top_prediction_from_entities(entities: Any) -> tuple[str | None, float]:
    best_label = None
    best_score = 0.0
    if not isinstance(entities, list):
        return best_label, best_score

    for entity in entities:
        if not isinstance(entity, dict):
            continue
        label = entity.get("label") or entity.get("type") or entity.get("class")
        score = entity.get("score") or entity.get("confidence") or 0.0
        try:
            score_float = float(score)
        except (TypeError, ValueError):
            continue
        if label in LABELS and score_float > best_score:
            best_label = label
            best_score = score_float
    return best_label, best_score


def _entity_text(label: str, description: str) -> str:
    return f"{label}: {description}"


def _skipped(warning: str, threshold: float) -> dict:
    return {
        "slug": "gliner",
        "name": "GLiNER",
        "available": False,
        "warning": warning,
        "threshold": threshold,
        "avg_latency_ms": None,
        "cost_usd": None,
        "results": [],
    }
