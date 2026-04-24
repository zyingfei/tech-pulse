"""Anthropic LLM tech relevance classifier."""

from __future__ import annotations

import json
import os
from time import perf_counter
from typing import Any, Sequence


DEFAULT_MODEL = "claude-haiku-4-5"
DEFAULT_INPUT_USD_PER_1M = 1.0
DEFAULT_OUTPUT_USD_PER_1M = 5.0


def classify(
    candidates: Sequence[tuple[str, str, bool]],
    threshold: float = 0.50,
    model: str = DEFAULT_MODEL,
) -> dict:
    """Classify candidates with Anthropic Messages API tool-mode JSON output."""
    if not os.environ.get("ANTHROPIC_API_KEY"):
        return _skipped("ANTHROPIC_API_KEY not set; skipping LLM approach", threshold)

    try:
        import anthropic
    except ImportError as exc:
        return _skipped(f"missing dependency: {exc.name or exc}", threshold)

    client = anthropic.Anthropic()
    started = perf_counter()
    total_input_tokens = 0
    total_output_tokens = 0
    results = []
    warning = None

    for label, description, expected in candidates:
        try:
            response = client.messages.create(
                model=model,
                max_tokens=250,
                temperature=0,
                system=(
                    "Classify whether an entity is technology-related. "
                    "Use the required tool and keep the reason short."
                ),
                messages=[
                    {
                        "role": "user",
                        "content": (
                            "Is this a technology-related entity? Respond with "
                            "{category: <category>, is_tech: <bool>, "
                            "confidence: <0..1>, reason: <short string>}.\n\n"
                            f"Entity: {label}\nDescription: {description}"
                        ),
                    }
                ],
                tools=[_classification_tool()],
                tool_choice={"type": "tool", "name": "classify_entity"},
            )
        except Exception as exc:  # noqa: BLE001 - keep the bake-off report partial.
            warning = f"LLM call failed for {label}: {exc}"
            break

        usage = getattr(response, "usage", None)
        total_input_tokens += int(getattr(usage, "input_tokens", 0) or 0)
        total_output_tokens += int(getattr(usage, "output_tokens", 0) or 0)

        parsed = _extract_tool_json(response)
        confidence = _clamp_float(parsed.get("confidence"), default=0.0)
        is_tech = bool(parsed.get("is_tech", False))
        score = confidence if is_tech else 1.0 - confidence
        predicted = score >= threshold
        results.append(
            {
                "label": label,
                "description": description,
                "expected": expected,
                "predicted": predicted,
                "score": score,
                "correct": predicted == expected,
                "category": str(parsed.get("category") or "unknown"),
                "reason": str(parsed.get("reason") or ""),
            }
        )

    elapsed_ms = (perf_counter() - started) * 1000
    return {
        "slug": "llm",
        "name": "LLM",
        "available": bool(results),
        "warning": warning,
        "threshold": threshold,
        "avg_latency_ms": elapsed_ms / len(results) if results else None,
        "cost_usd": _estimate_cost(total_input_tokens, total_output_tokens),
        "results": results,
    }


def _classification_tool() -> dict:
    return {
        "name": "classify_entity",
        "description": "Return the technology relevance classification.",
        "input_schema": {
            "type": "object",
            "properties": {
                "category": {"type": "string"},
                "is_tech": {"type": "boolean"},
                "confidence": {"type": "number", "minimum": 0, "maximum": 1},
                "reason": {"type": "string"},
            },
            "required": ["category", "is_tech", "confidence", "reason"],
            "additionalProperties": False,
        },
    }


def _extract_tool_json(response: Any) -> dict:
    for block in getattr(response, "content", []):
        if getattr(block, "type", None) == "tool_use":
            tool_input = getattr(block, "input", None)
            return tool_input if isinstance(tool_input, dict) else {}
    for block in getattr(response, "content", []):
        if getattr(block, "type", None) == "text":
            text = getattr(block, "text", "")
            try:
                payload = json.loads(text)
            except json.JSONDecodeError:
                return {}
            return payload if isinstance(payload, dict) else {}
    return {}


def _clamp_float(value: Any, default: float) -> float:
    try:
        parsed = float(value)
    except (TypeError, ValueError):
        return default
    return max(0.0, min(1.0, parsed))


def _estimate_cost(input_tokens: int, output_tokens: int) -> float:
    input_rate = float(
        os.environ.get("ANTHROPIC_INPUT_USD_PER_1M", DEFAULT_INPUT_USD_PER_1M)
    )
    output_rate = float(
        os.environ.get("ANTHROPIC_OUTPUT_USD_PER_1M", DEFAULT_OUTPUT_USD_PER_1M)
    )
    return (input_tokens / 1_000_000 * input_rate) + (
        output_tokens / 1_000_000 * output_rate
    )


def _skipped(warning: str, threshold: float) -> dict:
    return {
        "slug": "llm",
        "name": "LLM",
        "available": False,
        "warning": warning,
        "threshold": threshold,
        "avg_latency_ms": None,
        "cost_usd": None,
        "results": [],
    }

