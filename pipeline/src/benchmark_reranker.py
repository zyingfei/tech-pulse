"""Replay a frozen active.csv through the same HTTP endpoint used by the gateway."""

from __future__ import annotations

import argparse
import csv
import json
import math
import time
from collections import defaultdict
from pathlib import Path
from statistics import fmean
from urllib.request import Request, urlopen

import compute_eval_metrics as metrics
from eval_graduation_gate import compare

DATA = Path(__file__).resolve().parents[2] / "data/eval"


def score(endpoint, query, names):
    payload = json.dumps({"query": query, "names": names}).encode()
    request = Request(endpoint, payload, {"Content-Type": "application/json"})
    with urlopen(request, timeout=15) as response:
        scores = json.load(response)["scores"]
    if (
        not isinstance(scores, list)
        or len(scores) != len(names)
        or any(type(x) not in (float, int) or not math.isfinite(x) for x in scores)
    ):
        # A benchmark should never silently include fallback traffic as model output.
        raise ValueError("Invalid cross-encoder response")
    return scores


def exact_metrics(ranked, expected):
    """Require whole names, count a repeated hit once, retain its original rank."""
    grades = {
        e["expected_canonical_name"].strip().casefold(): int(e["relevance"])
        for e in expected
    }
    remaining = grades.copy()
    gains = [remaining.pop(r["canonical_name"].strip().casefold(), 0) for r in ranked]
    ideal = sorted(grades.values(), reverse=True)

    def dcg(values):
        return sum((2**g - 1) / math.log2(i + 2) for i, g in enumerate(values))

    def rr(values):
        return next((1 / i for i, g in enumerate(values, 1) if g >= 3), 0.0)

    return {
        "ndcg@5": dcg(gains[:5]) / (dcg(ideal[:5]) or 1),
        "ndcg@10": dcg(gains[:10]) / (dcg(ideal[:10]) or 1),
        "mrr": rr(gains),
        "mrr@10": rr(gains[:10]),
        "recall@10": sum(g >= 4 for g in gains[:10])
        / (sum(g >= 4 for g in ideal) or 1),
    }


def blend(first_stage, logits, weight=0.1):
    """Same blend as the gateway's CrossEncoderReranker: standardized logits nudge the score."""
    mean = fmean(logits)
    spread = math.sqrt(fmean((x - mean) ** 2 for x in logits)) + 1e-6
    return [s + weight * (x - mean) / spread for s, x in zip(first_stage, logits)]


def legacy_metrics(ranked, expected):
    return {
        "ndcg@5": metrics.ndcg_at_k(ranked, expected, 5),
        "ndcg@10": metrics.ndcg_at_k(ranked, expected, 10),
        "mrr": metrics.mrr(ranked, expected),
        "recall@10": metrics.recall_at_k(ranked, expected),
    }


def latency(samples):
    ordered = sorted(samples)
    return {
        f"p{p}_ms": round(ordered[math.ceil(len(samples) * p / 100) - 1], 2)
        for p in (50, 95)
    }


def summarize(pairs):
    summary = {}
    for label, evaluator in (("exact", exact_metrics), ("legacy", legacy_metrics)):
        results = {}
        for name in ("active", "reranked"):
            rows = [evaluator(pair[name], pair["expected"]) for pair in pairs]
            results[name] = {
                key + "_mean": round(fmean(row[key] for row in rows), 6)
                for key in rows[0]
            }
        results["passes_0.01_margin"] = compare(
            results["active"], results["reranked"], 0.01
        )[0]
        summary[label] = results
    summary["queries"] = len(pairs)
    summary["pairs"] = sum(len(p["active"]) for p in pairs)
    summary["queries_with_exact_relevant_candidate"] = sum(
        exact_metrics(p["active"], p["expected"])["mrr"] > 0 for p in pairs
    )
    summary["added_http_latency"] = latency([p["ms"] for p in pairs])
    return summary


def replay(snapshot, split, endpoint, output, catalog=None):
    queries = metrics.load_queries(DATA / "queries.csv")
    truth = metrics.load_ground_truth(DATA / "ground_truth.csv")
    pools = defaultdict(list)
    base_ms, semantic = {}, {}
    if catalog:
        for run in json.loads(catalog.read_text()):
            query = run["query"]
            if (
                queries[query]["split"] != split
                # The semantic path drops the product named in an "alternative" query.
                or not 48 <= len(run["names"]) <= 50
                or query in pools
            ):
                raise ValueError("Unexpected catalog pool")
            base_ms[query] = run["elapsedMs"]
            if run.get("scores"):
                semantic[query] = run
            pools[query] = [
                {"canonical_name": name, "rank": i + 1}
                for i, name in enumerate(run["names"])
            ]
    else:
        for row in metrics.load_combined(snapshot):
            if row["scorer"] == "active" and queries[row["query"]]["split"] == split:
                pools[row["query"]].append(row)
    if len(pools) != sum(q["split"] == split for q in queries.values()):
        raise ValueError(f"Incomplete active snapshot for {split}")

    score(endpoint, "warm up", ["Java", "Python"])
    pairs, audit = [], []
    for query, rows in pools.items():
        rows.sort(key=lambda r: int(r["rank"]))
        names = [r["canonical_name"] for r in rows]
        if not truth.get(query) or not 2 <= len(rows) <= 50 or not all(names):
            raise ValueError(
                f"Invalid candidate pool or missing judgments for {query!r}"
            )
        start = time.perf_counter()
        if run := semantic.get(query):
            logits = score(endpoint, run["rerankQuery"], run["texts"])
            ranking = blend(run["scores"], logits)
        else:
            ranking = logits = score(endpoint, query, names)
        order = sorted(range(len(rows)), key=ranking.__getitem__, reverse=True)
        elapsed = (time.perf_counter() - start) * 1000
        pairs.append(
            {
                "active": rows,
                "reranked": [rows[i] for i in order],
                "expected": truth[query],
                "ms": elapsed,
            }
        )
        # Logits correspond positionally to the active rank order.
        audit.append(
            [query, round(elapsed, 2), json.dumps(logits, separators=(",", ":"))]
        )
        if catalog:
            audit[-1].extend([base_ms[query], json.dumps(names, separators=(",", ":"))])
    summary = summarize(pairs)
    if catalog:
        summary["catalog_rank_latency"] = latency(list(base_ms.values()))
        summary["catalog_plus_http_latency"] = latency([r[1] + r[3] for r in audit])
    output.mkdir(parents=True, exist_ok=True)
    with (output / f"{split}.csv").open("w", newline="") as f:
        writer = csv.writer(f, lineterminator="\n")
        header = ["query", "added_ms", "logits_in_active_order"]
        if catalog:
            header.extend(["catalog_ms", "catalog_order"])
        writer.writerow(header)
        writer.writerows(audit)
    (output / f"{split}.json").write_text(json.dumps(summary, indent=2) + "\n")
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--split", choices=("train", "val", "test"), default="train")
    parser.add_argument(
        "--snapshot", type=Path, default=DATA / "20260422-0744/active.csv"
    )
    parser.add_argument(
        "--catalog",
        type=Path,
        help="Replay Search output from the CatalogReplay driver instead of Discover",
    )
    parser.add_argument("--endpoint", default="http://127.0.0.1:8112/v1/rerank")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    print(
        json.dumps(
            replay(args.snapshot, args.split, args.endpoint, args.output, args.catalog),
            indent=2,
        )
    )
