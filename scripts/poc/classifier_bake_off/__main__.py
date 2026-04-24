"""Run the POC-2 classifier bake-off."""

from __future__ import annotations

import argparse
import sys
from collections.abc import Iterable
from datetime import UTC, datetime
from pathlib import Path

from .fixtures import FIXTURES


APPROACH_COLUMNS = {
    "embedding": ("Emb score", "Emb ✓"),
    "gliner": ("GLiNER score", "GLiNER ✓"),
    "llm": ("LLM score", "LLM ✓"),
}


def main(argv: list[str] | None = None) -> int:
    args = _parse_args(argv)
    candidates = FIXTURES[: args.limit] if args.limit else FIXTURES
    selected = _selected_approaches(args.approach)

    reports = {}
    for approach in selected:
        try:
            report = _run_approach(approach, candidates, args)
        except Exception as exc:  # noqa: BLE001 - keep bake-off reports partial.
            report = _exception_report(approach, exc)
        reports[approach] = report
        if report.get("warning"):
            print(f"warning: {report['name']}: {report['warning']}", file=sys.stderr)

    markdown = _render_report(candidates, reports)
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(markdown, encoding="utf-8")
    print(f"wrote {out_path}")
    return 0


def _parse_args(argv: list[str] | None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--approach",
        choices=["embedding", "gliner", "llm", "all"],
        default="all",
        help="classifier approach to run",
    )
    parser.add_argument(
        "--out",
        default="scripts/poc/classifier_bake_off/results.md",
        help="markdown report output path",
    )
    parser.add_argument("--limit", type=int, default=None, help="limit fixture count")
    parser.add_argument(
        "--emb-threshold",
        type=float,
        default=0.55,
        help="embedding centroid acceptance threshold",
    )
    parser.add_argument(
        "--gliner-threshold",
        type=float,
        default=0.50,
        help="GLiNER top-label acceptance threshold",
    )
    parser.add_argument(
        "--llm-threshold",
        type=float,
        default=0.50,
        help="LLM tech-score acceptance threshold",
    )
    return parser.parse_args(argv)


def _selected_approaches(approach: str) -> list[str]:
    if approach == "all":
        return ["embedding", "gliner", "llm"]
    return [approach]


def _run_approach(
    approach: str, candidates: list[tuple[str, str, bool]], args: argparse.Namespace
) -> dict:
    if approach == "embedding":
        from . import embedding_classifier

        return embedding_classifier.classify(candidates, threshold=args.emb_threshold)
    if approach == "gliner":
        from . import gliner_classifier

        return gliner_classifier.classify(candidates, threshold=args.gliner_threshold)
    if approach == "llm":
        from . import llm_classifier

        return llm_classifier.classify(candidates, threshold=args.llm_threshold)
    raise ValueError(f"unknown approach: {approach}")


def _exception_report(approach: str, exc: Exception) -> dict:
    name = {
        "embedding": "Emb centroid",
        "gliner": "GLiNER",
        "llm": "LLM",
    }.get(approach, approach)
    return {
        "slug": approach,
        "name": name,
        "available": False,
        "warning": f"backend failed: {exc}",
        "threshold": None,
        "avg_latency_ms": None,
        "cost_usd": None,
        "results": [],
    }


def _render_report(
    candidates: list[tuple[str, str, bool]], reports: dict[str, dict]
) -> str:
    timestamp = datetime.now(UTC).strftime("%Y-%m-%d %H:%M:%SZ")
    lines = [f"# Classifier bake-off results - {timestamp}", ""]
    lines.extend(_render_unified_table(candidates, reports))
    lines.extend(["", "## Summary"])
    for slug in ("embedding", "gliner", "llm"):
        lines.append(_summary_line(slug, reports.get(slug)))
    lines.extend(["", "## Approach reports"])
    for slug in ("embedding", "gliner", "llm"):
        report = reports.get(slug)
        if report:
            lines.extend(["", *_render_approach_report(report)])
    lines.append("")
    return "\n".join(lines)


def _render_unified_table(
    candidates: list[tuple[str, str, bool]], reports: dict[str, dict]
) -> Iterable[str]:
    headers = ["Candidate", "Expected"]
    for slug in ("embedding", "gliner", "llm"):
        score_header, ok_header = APPROACH_COLUMNS[slug]
        headers.extend([score_header, ok_header])

    rows = []
    for label, _, expected in candidates:
        row = [label, "tech" if expected else "non"]
        for slug in ("embedding", "gliner", "llm"):
            result = _result_by_label(reports.get(slug), label)
            row.extend([_score_cell(result), _ok_cell(result)])
        rows.append(row)
    return _markdown_table(headers, rows)


def _render_approach_report(report: dict) -> list[str]:
    lines = [f"### {report['name']}"]
    if not report.get("available"):
        lines.append(f"Skipped: {report.get('warning') or 'not run'}")
        return lines
    if report.get("warning"):
        lines.append(f"Warning: {report['warning']}")
    lines.append(
        "Threshold: "
        f"{report['threshold']:.2f}; avg latency: "
        f"{_latency(report.get('avg_latency_ms'))}; "
        f"cost: {_cost(report.get('cost_usd'))}"
    )
    headers = ["Candidate", "Expected", "Score", "Predicted", "✓", "Category", "Reason"]
    rows = [
        [
            result["label"],
            "tech" if result["expected"] else "non",
            _score_cell(result),
            "tech" if result["predicted"] else "non",
            _ok_cell(result),
            result.get("category") or "",
            result.get("reason") or "",
        ]
        for result in report["results"]
    ]
    lines.extend(_markdown_table(headers, rows))
    return lines


def _summary_line(slug: str, report: dict | None) -> str:
    name = {
        "embedding": "Emb centroid",
        "gliner": "GLiNER",
        "llm": "LLM",
    }[slug]
    if not report:
        return f"- **{name}**: not run."
    if not report.get("available"):
        return f"- **{name}**: skipped ({report.get('warning') or 'unavailable'})."

    total = len(report["results"])
    correct = sum(1 for result in report["results"] if result["correct"])
    accuracy = (correct / total * 100) if total else 0.0
    cost = ""
    if report.get("cost_usd") is not None:
        cost = f" Cost: {_cost(report['cost_usd'])}."
    return (
        f"- **{name}**: {correct}/{total} correct ({accuracy:.0f}%). "
        f"Avg latency: {_latency(report.get('avg_latency_ms'))}.{cost}"
    )


def _result_by_label(report: dict | None, label: str) -> dict | None:
    if not report or not report.get("available"):
        return None
    for result in report["results"]:
        if result["label"] == label:
            return result
    return None


def _score_cell(result: dict | None) -> str:
    if not result:
        return "-"
    return f"{float(result['score']):.2f}"


def _ok_cell(result: dict | None) -> str:
    if not result:
        return "-"
    return "✓" if result["correct"] else "✗"


def _latency(value: float | None) -> str:
    if value is None:
        return "n/a"
    return f"{value:.0f} ms"


def _cost(value: float | None) -> str:
    if value is None:
        return "n/a"
    return f"${value:.4f}"


def _markdown_table(headers: list[str], rows: list[list[str]]) -> list[str]:
    lines = [
        "| " + " | ".join(headers) + " |",
        "| " + " | ".join("---" for _ in headers) + " |",
    ]
    for row in rows:
        lines.append("| " + " | ".join(_escape_markdown(str(cell)) for cell in row) + " |")
    return lines


def _escape_markdown(value: str) -> str:
    return value.replace("|", "\\|").replace("\n", " ")


if __name__ == "__main__":
    raise SystemExit(main())

