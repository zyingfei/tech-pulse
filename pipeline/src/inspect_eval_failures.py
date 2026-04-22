#!/usr/bin/env python3
"""Show the worst-failing eval queries per scorer so a human (or LLM) can
diagnose WHY the ranker is wrong. Reads an eval round produced by
``run_eval_queries.py`` + ``compute_eval_metrics.py`` and emits a
Markdown report. Designed for the disciplined offline loop:

    1. LLM generates benchmark candidates.
    2. Human/LLM validates labels.
    3. Test set is locked.
    4. Each PR creates an eval round artifact.
    5. We inspect raw failures.   ← this script
    6. We improve candidate generation/scoring.
    7. Shadow scorer only graduates after beating active on held-out eval.

Defaults to train+val only. Test queries are hidden unless ``--show-test``
is passed (and only call that for the final PR-closing gate, never during
iteration).
"""
from __future__ import annotations

import argparse
import csv
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

from compute_eval_metrics import (  # noqa: E402
    _graded_relevance,
    load_combined,
    load_ground_truth,
    load_queries,
    mrr,
    ndcg_at_k,
    precision_at_k,
    recall_at_k,
)

DEFAULT_TOP_K = 5


def per_query_rows(
    combined: list[dict],
    queries: dict[str, dict],
    ground: dict[str, list[dict]],
    hide_test: bool,
) -> list[dict]:
    """Compute per-(scorer, query) metrics + top-k vs. expected diff."""
    by_scorer_query: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for row in combined:
        by_scorer_query[(row["scorer"], row["query"])].append(row)
    for rows in by_scorer_query.values():
        rows.sort(key=lambda r: int(r.get("rank") or 0))

    out: list[dict] = []
    for (scorer, query), ranked in by_scorer_query.items():
        qmeta = queries.get(query, {})
        split = qmeta.get("split", "unknown")
        if hide_test and split == "test":
            continue
        expected = ground.get(query, [])
        top5 = ranked[:DEFAULT_TOP_K]
        got_names = [r.get("canonical_name", "") or r.get("entity_id", "") for r in top5]
        expected_top = sorted(
            expected, key=lambda e: int(e.get("relevance") or 0), reverse=True
        )[:DEFAULT_TOP_K]
        expected_names = [e.get("expected_canonical_name", "") for e in expected_top]

        out.append(
            {
                "scorer": scorer,
                "query": query,
                "intent": qmeta.get("intent", ""),
                "split": split,
                "ndcg@5": ndcg_at_k(ranked, expected, 5),
                "mrr": mrr(ranked, expected, 3),
                "recall@10": recall_at_k(ranked, expected, 10, 4),
                "precision@5": precision_at_k(ranked, expected, 5, 3),
                "got_top5": got_names,
                "expected_top5": expected_names,
                "got_relevances": [
                    _graded_relevance(n, expected) for n in got_names
                ],
            }
        )
    return out


def render_report(
    rows: list[dict],
    worst_n: int,
    eval_dir: Path,
    hide_test: bool,
) -> str:
    lines: list[str] = [
        "# Eval failure inspection",
        "",
        f"- Source: `{eval_dir}`",
        f"- Scope: `{'train+val' if hide_test else 'all splits'}`",
        f"- Showing worst {worst_n} per scorer by NDCG@5 (ascending).",
        "",
    ]
    by_scorer: dict[str, list[dict]] = defaultdict(list)
    for r in rows:
        by_scorer[r["scorer"]].append(r)

    for scorer in sorted(by_scorer.keys()):
        srows = by_scorer[scorer]
        srows.sort(key=lambda r: (r["ndcg@5"], r["mrr"]))
        worst = srows[:worst_n]
        zero_count = sum(1 for r in srows if r["ndcg@5"] == 0.0)
        lines += [
            f"## scorer: `{scorer}`",
            "",
            f"- queries scored: {len(srows)}",
            f"- queries with NDCG@5=0: {zero_count}",
            "",
        ]
        for r in worst:
            lines.append(
                f"### `{r['query']}`  _({r['split']} / {r['intent']})_"
            )
            lines.append("")
            lines.append(
                f"- NDCG@5={r['ndcg@5']:.3f}  MRR={r['mrr']:.3f}  "
                f"Recall@10={r['recall@10']:.3f}  P@5={r['precision@5']:.3f}"
            )
            lines.append(
                "- **Got**: "
                + ", ".join(
                    f"`{name}`(rel={rel})"
                    for name, rel in zip(r["got_top5"], r["got_relevances"])
                )
            )
            lines.append(
                "- **Expected**: "
                + ", ".join(f"`{n}`" for n in r["expected_top5"] if n)
            )
            lines.append("")

    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--eval-dir", type=Path, required=True)
    p.add_argument(
        "--queries",
        type=Path,
        default=Path(__file__).resolve().parents[2] / "data/eval/queries.csv",
    )
    p.add_argument(
        "--ground-truth",
        type=Path,
        default=Path(__file__).resolve().parents[2] / "data/eval/ground_truth.csv",
    )
    p.add_argument("--worst-n", type=int, default=10)
    p.add_argument(
        "--show-test",
        action="store_true",
        help="Include test-split failures. DO NOT use during iteration — only for final PR gate.",
    )
    p.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Write markdown report here. Default: <eval-dir>/failures.md.",
    )
    args = p.parse_args(argv)

    queries = load_queries(args.queries)
    ground = load_ground_truth(args.ground_truth)
    combined = load_combined(args.eval_dir / "combined.csv")
    if not combined:
        print(f"No combined.csv in {args.eval_dir}", file=sys.stderr)
        return 1

    rows = per_query_rows(combined, queries, ground, hide_test=not args.show_test)
    report = render_report(rows, args.worst_n, args.eval_dir, hide_test=not args.show_test)

    out_path = args.output or (args.eval_dir / "failures.md")
    out_path.write_text(report)
    # Also echo to stdout so it shows up in CI logs.
    sys.stdout.write(report)

    # Return a machine-readable summary row on stderr for scripting.
    by_scorer: dict[str, list[dict]] = defaultdict(list)
    for r in rows:
        by_scorer[r["scorer"]].append(r)
    for scorer, srows in sorted(by_scorer.items()):
        n = len(srows)
        zeros = sum(1 for r in srows if r["ndcg@5"] == 0.0)
        mean_ndcg = sum(r["ndcg@5"] for r in srows) / n if n else 0.0
        sys.stderr.write(
            f"[summary] scorer={scorer} n={n} zero_ndcg@5={zeros} mean_ndcg@5={mean_ndcg:.3f}\n"
        )

    return 0


if __name__ == "__main__":
    sys.exit(main())
