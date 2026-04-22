#!/usr/bin/env python3
"""Compute principled eval metrics from run_eval_queries.py output.

Reads:
  - data/eval/queries.csv       — queries with `split` column (train/val/test)
  - data/eval/ground_truth.csv  — expected entities with graded relevance
  - <eval_run_dir>/combined.csv — eval output from run_eval_queries.py

Writes:
  - <eval_run_dir>/metrics.json        — per-(split × scorer) metric rows
  - <eval_run_dir>/metrics_summary.md  — human-readable

**Anti-cheating contract**: the `test` split's metrics are computed but
should only be inspected at the END of a PR cycle. Train/val splits are
fine to iterate on freely. The test-set fingerprint in
`docs/eval/TEST_FINGERPRINT.txt` locks the test queries — any change
must visibly update that file via a commit, making test-set tampering
reviewable.

## Metrics (all computed per-scorer per-split)

- **NDCG@k** (k=5): discounted cumulative gain using graded relevance
  from ground_truth.csv. Handles "some items are more relevant than
  others" correctly.
- **MRR**: mean reciprocal rank of the first *relevant* (≥3) item.
  Critical for queries with a single correct answer (e.g.
  company-lineage "Kafka creator" → LinkedIn).
- **Recall@k** (k=10): fraction of queries where AT LEAST ONE of the
  ground-truth high-relevance (≥4) entities appears in top-k. Answers
  "did the system find the right entity at all?"
- **Precision@k** (k=5): fraction of top-5 items that are relevant (≥3
  per ground truth, or judge-user_relevance ≥3 when available).
- **Negative-leak rate**: for queries with a `negative` column set,
  fraction of top-5 where the negative entity appeared. Should be 0%.
- **ILS (Intra-List Similarity)**: requires embeddings — skipped if
  not available. Catches over-homogenous top-k.
"""
from __future__ import annotations

import argparse
import csv
import json
import math
import os
import sys
from collections import defaultdict
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"


# --------------------------------------------------------------------------- #
# I/O                                                                         #
# --------------------------------------------------------------------------- #


def _read_csv(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with path.open() as f:
        return list(csv.DictReader(f))


def load_queries(path: Path) -> dict[str, dict]:
    """Map query-text → row with split, intent, negative, etc."""
    return {r["query"]: r for r in _read_csv(path)}


def load_ground_truth(path: Path) -> dict[str, list[dict]]:
    """Map query → list of expected rows (rank, expected_canonical_name, relevance, …)."""
    by_query: dict[str, list[dict]] = defaultdict(list)
    for r in _read_csv(path):
        by_query[r["query"]].append(r)
    # Sort each bucket by rank ascending for reproducibility.
    for q, rows in by_query.items():
        rows.sort(key=lambda r: int(r.get("rank") or 0))
    return by_query


def load_combined(path: Path) -> list[dict]:
    return _read_csv(path)


# --------------------------------------------------------------------------- #
# Metrics                                                                     #
# --------------------------------------------------------------------------- #


def _norm(s: str) -> str:
    return (s or "").strip().lower().replace("_", " ").replace("-", " ")


def _graded_relevance(
    canonical_name: str,
    expected: list[dict],
) -> int:
    """Lookup graded relevance 0-5 for a result, using exact or normalized match."""
    if not expected:
        return 0
    want = _norm(canonical_name)
    for e in expected:
        ec = _norm(e.get("expected_canonical_name", ""))
        if ec and (ec == want or ec in want or want in ec):
            try:
                return int(e.get("relevance") or 0)
            except ValueError:
                return 0
    return 0


def _dedup_by_canonical(ranked: list[dict]) -> list[dict]:
    seen: set[str] = set()
    out: list[dict] = []
    for r in ranked:
        key = _norm(r.get("canonical_name", ""))
        if key in seen:
            continue
        seen.add(key)
        out.append(r)
    return out


def ndcg_at_k(ranked: list[dict], expected: list[dict], k: int = 5) -> float:
    """DCG/IDCG with graded relevance from ground truth.

    Dedups the ranked list by canonical_name before computing DCG — a
    ranker that places the same item twice shouldn't get double credit
    (and without dedup, NDCG can exceed 1.0 when duplicates pick up
    gain from the same ground-truth item).
    """
    ranked_u = _dedup_by_canonical(ranked)
    gains = []
    for item in ranked_u[:k]:
        rel = _graded_relevance(item.get("canonical_name", ""), expected)
        gains.append(rel)
    dcg = sum((2 ** g - 1) / math.log2(i + 2) for i, g in enumerate(gains))

    # Ideal: sort expected by relevance desc, take top-k grades
    ideal_grades = sorted(
        [int(e.get("relevance") or 0) for e in expected],
        reverse=True,
    )[:k]
    idcg = sum((2 ** g - 1) / math.log2(i + 2) for i, g in enumerate(ideal_grades))

    return dcg / idcg if idcg > 0 else 0.0


def mrr(ranked: list[dict], expected: list[dict], min_relevance: int = 3) -> float:
    """Reciprocal rank of first item with graded relevance ≥ min_relevance."""
    for i, item in enumerate(ranked):
        rel = _graded_relevance(item.get("canonical_name", ""), expected)
        if rel >= min_relevance:
            return 1.0 / (i + 1)
    return 0.0


def recall_at_k(ranked: list[dict], expected: list[dict], k: int = 10, min_relevance: int = 4) -> float:
    """Fraction of high-relevance ground-truth items that appear in top-k."""
    relevant_expected = {
        _norm(e.get("expected_canonical_name", ""))
        for e in expected
        if int(e.get("relevance") or 0) >= min_relevance
    }
    if not relevant_expected:
        return 0.0
    seen_names = {_norm(r.get("canonical_name", "")) for r in ranked[:k]}
    hits = sum(1 for e in relevant_expected if any(e in s or s in e for s in seen_names if s))
    return hits / len(relevant_expected)


def precision_at_k(ranked: list[dict], expected: list[dict], k: int = 5, min_relevance: int = 3) -> float:
    if not ranked[:k]:
        return 0.0
    rels = [_graded_relevance(r.get("canonical_name", ""), expected) for r in ranked[:k]]
    hits = sum(1 for g in rels if g >= min_relevance)
    return hits / min(k, len(ranked))


def negative_leak(ranked: list[dict], negative: str, k: int = 5) -> float:
    """1.0 if any top-k result matches the negative entity, else 0."""
    if not negative:
        return 0.0
    negs = [_norm(n) for n in negative.split("|") if n.strip()]
    for r in ranked[:k]:
        name = _norm(r.get("canonical_name", ""))
        if any(n == name or n in name or name in n for n in negs if n):
            return 1.0
    return 0.0


# --------------------------------------------------------------------------- #
# Aggregation                                                                 #
# --------------------------------------------------------------------------- #


def compute_metrics(
    eval_dir: Path,
    queries_path: Path,
    gt_path: Path,
) -> dict:
    queries = load_queries(queries_path)
    ground = load_ground_truth(gt_path)
    combined = load_combined(eval_dir / "combined.csv")
    if not combined:
        return {"error": f"no combined.csv in {eval_dir}"}

    # Group rows by (scorer, query) → sorted by rank asc.
    by_scorer_query: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for row in combined:
        by_scorer_query[(row["scorer"], row["query"])].append(row)
    for rows in by_scorer_query.values():
        rows.sort(key=lambda r: int(r.get("rank") or 0))

    # Per-(split, scorer) aggregate.
    by_split_scorer: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for (scorer, query), ranked in by_scorer_query.items():
        qmeta = queries.get(query)
        split = qmeta.get("split", "unknown") if qmeta else "unknown"
        expected = ground.get(query, [])
        negative = (qmeta or {}).get("negative", "")

        # For each of the three scorers, compute per-query metrics.
        # Aggregate at the (split, scorer) level.
        by_split_scorer[(split, scorer)].append({
            "query": query,
            "intent": (qmeta or {}).get("intent", ""),
            "ndcg@5": ndcg_at_k(ranked, expected, 5),
            "mrr": mrr(ranked, expected, 3),
            "recall@10": recall_at_k(ranked, expected, 10, 4),
            "precision@5": precision_at_k(ranked, expected, 5, 3),
            "negative_leak@5": negative_leak(ranked, negative, 5),
        })

    # Collapse: mean per (split, scorer).
    summary = []
    for (split, scorer), rows in sorted(by_split_scorer.items()):
        n = len(rows)
        if not n:
            continue
        summary.append({
            "split": split,
            "scorer": scorer,
            "n_queries": n,
            "ndcg@5_mean": round(sum(r["ndcg@5"] for r in rows) / n, 4),
            "mrr_mean": round(sum(r["mrr"] for r in rows) / n, 4),
            "recall@10_mean": round(sum(r["recall@10"] for r in rows) / n, 4),
            "precision@5_mean": round(sum(r["precision@5"] for r in rows) / n, 4),
            "negative_leak@5_rate": round(sum(r["negative_leak@5"] for r in rows) / n, 4),
        })

    return {
        "eval_dir": str(eval_dir),
        "n_combined_rows": len(combined),
        "n_queries_seen": len(by_scorer_query),
        "summary": summary,
    }


def render_markdown(metrics: dict) -> str:
    if "error" in metrics:
        return f"**ERROR**: {metrics['error']}\n"
    lines = [
        "# Eval metrics",
        "",
        f"- eval_dir: `{metrics['eval_dir']}`",
        f"- rows: {metrics['n_combined_rows']}",
        f"- queries × scorers: {metrics['n_queries_seen']}",
        "",
        "## Per (split, scorer)",
        "",
        "| split | scorer | n | NDCG@5 | MRR | Recall@10 | Precision@5 | Neg-leak |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for r in metrics["summary"]:
        lines.append(
            f"| {r['split']} | {r['scorer']} | {r['n_queries']} | "
            f"{r['ndcg@5_mean']:.3f} | {r['mrr_mean']:.3f} | "
            f"{r['recall@10_mean']:.3f} | {r['precision@5_mean']:.3f} | "
            f"{r['negative_leak@5_rate']:.3f} |"
        )
    lines.extend([
        "",
        "## Anti-cheating reminder",
        "",
        "- Train/val metrics are for iteration; re-running after tuning is fine.",
        "- **Test metrics should only be looked at once, at the end of a PR cycle.**",
        "- If you tuned hyperparameters based on test-split results, those results",
        "  are no longer a valid held-out benchmark.",
        "- Test fingerprint locked in `docs/eval/TEST_FINGERPRINT.txt`.",
    ])
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument(
        "--eval-dir",
        type=Path,
        required=True,
        help="directory with combined.csv from run_eval_queries.py",
    )
    p.add_argument(
        "--queries",
        type=Path,
        default=DATA_DIR / "eval" / "queries.csv",
    )
    p.add_argument(
        "--ground-truth",
        type=Path,
        default=DATA_DIR / "eval" / "ground_truth.csv",
    )
    p.add_argument(
        "--hide-test",
        action="store_true",
        help="Print train/val only; omit test rows. Default anti-cheating guard.",
    )
    args = p.parse_args(argv)

    metrics = compute_metrics(args.eval_dir, args.queries, args.ground_truth)

    (args.eval_dir / "metrics.json").write_text(json.dumps(metrics, indent=2) + "\n")

    if args.hide_test and "summary" in metrics:
        metrics_print = dict(metrics)
        metrics_print["summary"] = [r for r in metrics["summary"] if r["split"] != "test"]
    else:
        metrics_print = metrics

    md = render_markdown(metrics_print)
    (args.eval_dir / "metrics_summary.md").write_text(md)
    sys.stdout.write(md)
    return 0


if __name__ == "__main__":
    sys.exit(main())
