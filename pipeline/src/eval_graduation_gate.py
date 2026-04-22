#!/usr/bin/env python3
"""Shadow-scorer graduation gate.

The disciplined offline loop says: a shadow scorer only graduates (becomes
the new active) after beating active on held-out eval. This script is the
machine check for that.

Reads `metrics.json` produced by `compute_eval_metrics.py` and tests:

  - On the **val** split (held out during iteration):
      shadow NDCG@5_mean  >=  active NDCG@5_mean + --margin
      shadow MRR_mean     >=  active MRR_mean     + --margin
  - Optionally also check test (only for the ONE final gate per PR).

Exit 0 if shadow graduates, exit 1 otherwise. Prints a per-split comparison
table either way so the decision is inspectable.

Default margin: 0.01 absolute (1pp of NDCG). Tune if your benchmark noise
floor is higher; don't tune it based on test-split numbers.
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path


def find_row(summary: list[dict], split: str, scorer: str) -> dict | None:
    for r in summary:
        if r["split"] == split and r["scorer"] == scorer:
            return r
    return None


def compare(active: dict, shadow: dict, margin: float) -> tuple[bool, list[str]]:
    """Return (shadow_graduates, explanation_lines)."""
    lines: list[str] = []
    passed = True
    for metric in ("ndcg@5_mean", "mrr_mean"):
        a = float(active.get(metric, 0.0))
        s = float(shadow.get(metric, 0.0))
        delta = s - a
        ok = delta >= margin
        lines.append(
            f"  {metric:17s}  active={a:.3f}  shadow={s:.3f}  "
            f"Δ={delta:+.3f}  margin={margin:+.3f}  {'PASS' if ok else 'FAIL'}"
        )
        passed = passed and ok
    return passed, lines


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--metrics", type=Path, required=True)
    p.add_argument(
        "--splits",
        default="val",
        help="Comma-separated splits to gate on. Default: val. "
        "At final PR gate also include 'test' — ONCE.",
    )
    p.add_argument("--active-scorer", default="active")
    p.add_argument("--shadow-scorer", default="shadow")
    p.add_argument("--margin", type=float, default=0.01)
    args = p.parse_args(argv)

    metrics = json.loads(args.metrics.read_text())
    summary = metrics.get("summary", [])
    if not summary:
        print(f"[gate] no metrics.summary in {args.metrics}", file=sys.stderr)
        return 2

    splits = [s.strip() for s in args.splits.split(",") if s.strip()]
    all_passed = True
    for split in splits:
        active = find_row(summary, split, args.active_scorer)
        shadow = find_row(summary, split, args.shadow_scorer)
        if not active or not shadow:
            print(
                f"[gate] {split}: missing scorer row "
                f"(active={'Y' if active else 'N'}, shadow={'Y' if shadow else 'N'})"
            )
            all_passed = False
            continue
        ok, lines = compare(active, shadow, args.margin)
        print(f"[gate] split={split} ({'GRADUATES' if ok else 'BLOCKED'}):")
        for line in lines:
            print(line)
        all_passed = all_passed and ok

    print(
        f"[gate] overall: shadow {'GRADUATES' if all_passed else 'DOES NOT graduate'}"
    )
    return 0 if all_passed else 1


if __name__ == "__main__":
    sys.exit(main())
