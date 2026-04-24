"""GLiNER or NER-sidecar tech relevance classifier."""

from __future__ import annotations

import os
from time import perf_counter
from typing import Any, Sequence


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
    """Classify candidates via NER sidecar when configured, else local GLiNER."""
    sidecar_url = os.environ.get("NER_SIDECAR_URL")
    warning = None
    if sidecar_url:
        try:
            return _classify_with_sidecar(candidates, threshold, sidecar_url)
        except Exception as exc:  # noqa: BLE001 - this is a best-effort POC backend.
            warning = f"NER_SIDECAR_URL failed, falling back to local GLiNER: {exc}"

    try:
        from gliner import GLiNER
    except ImportError as exc:
        message = f"missing dependency: {exc.name or exc}"
        if warning:
            message = f"{warning}; {message}"
        return _skipped(message, threshold)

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
        "warning": warning,
        "threshold": threshold,
        "avg_latency_ms": elapsed_ms / len(candidates) if candidates else 0.0,
        "cost_usd": None,
        "results": results,
    }


def _classify_with_sidecar(
    candidates: Sequence[tuple[str, str, bool]], threshold: float, base_url: str
) -> dict:
    import requests

    started = perf_counter()
    results = []
    endpoint = f"{base_url.rstrip('/')}/ner"
    with requests.Session() as session:
        for label, description, expected in candidates:
            response = session.post(
                endpoint,
                json={"text": _entity_text(label, description), "labels": LABELS},
                timeout=10,
            )
            response.raise_for_status()
            top_label, score = _top_sidecar_prediction(response.json())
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
                    "reason": f"top sidecar label: {top_label or 'none'}",
                }
            )

    elapsed_ms = (perf_counter() - started) * 1000
    return {
        "slug": "gliner",
        "name": "GLiNER",
        "available": True,
        "warning": f"used NER sidecar at {endpoint}",
        "threshold": threshold,
        "avg_latency_ms": elapsed_ms / len(candidates) if candidates else 0.0,
        "cost_usd": None,
        "results": results,
    }


def _top_local_prediction(model: Any, text: str, threshold: float) -> tuple[str | None, float]:
    entities = model.predict_entities(text, LABELS, threshold=threshold)
    return _top_prediction_from_entities(entities)


def _top_sidecar_prediction(payload: Any) -> tuple[str | None, float]:
    if isinstance(payload, dict):
        for key in ("entities", "predictions", "results", "data"):
            if key in payload:
                return _top_prediction_from_entities(payload[key])
    if isinstance(payload, list):
        return _top_prediction_from_entities(payload)
    return None, 0.0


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

