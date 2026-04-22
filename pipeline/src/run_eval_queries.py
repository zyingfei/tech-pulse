#!/usr/bin/env python3
"""Multi-slice eval CLI.

Fires each query in ``queries.csv`` against the alpha GraphQL gateway under
each scorer ({active, shadow, baseline-linear}), captures score /
reason_codes / top feature, and emits per-scorer CSVs plus a combined CSV
into ``--output`` ready for judge prompting.

Canonical row shape (shared with the ground-truth CSV, merged at judge time)::

    query,intent,persona,time_context,expected_entity,rank,relevance,
    relation_type,reason,negative,scorer,score,reason_codes,top_feature,
    user_relevance,user_comment

- ``query`` through ``negative`` are propagated straight from the input
  queries.csv. ``expected_entity`` / ``rank`` / ``relevance`` /
  ``relation_type`` / ``reason`` are *left empty* here — they live in
  ``ground_truth.csv`` and are merged with this output by the judge prompt.
- ``scorer`` / ``score`` / ``reason_codes`` / ``top_feature`` are
  populated from the GraphQL response; ``rank`` (the returned rank of each
  item) is populated separately on each eval row.
- ``user_relevance`` / ``user_comment`` are emitted empty for the judge to
  fill in-place.

Usage::

    uv run python pipeline/src/run_eval_queries.py \
        --queries data/eval/queries.csv \
        --output  data/eval/20260421-1200/ \
        --gateway-url http://192.168.10.133:30080/graphql \
        --limit 20 \
        --scorers active,shadow,baseline-linear

Self-throttles at 500ms between HTTP calls to avoid hammering alpha. Errors
from one scorer / one query are logged and noted in ``metadata.json``; other
combinations continue.
"""

from __future__ import annotations

import argparse
import csv
import json
import logging
import sys
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

# --------------------------------------------------------------------------
# Canonical row shape (kept in sync with data/eval/example/combined.csv)
# --------------------------------------------------------------------------

CSV_COLUMNS: list[str] = [
    "query",
    "intent",
    "persona",
    "time_context",
    "expected_entity",
    "rank",
    "relevance",
    "relation_type",
    "reason",
    "negative",
    "scorer",
    "entity_id",
    "canonical_name",
    "score",
    "reason_codes",
    "top_feature",
    "user_relevance",
    "user_comment",
]

DEFAULT_SCORERS = ("active", "shadow", "baseline-linear")
DEFAULT_THROTTLE_SEC = 0.5
DEFAULT_HTTP_TIMEOUT = 30.0

LOG = logging.getLogger("run_eval_queries")


# --------------------------------------------------------------------------
# Dataclasses
# --------------------------------------------------------------------------


@dataclass
class QueryRow:
    """One row from the input queries.csv (ground-truth-less)."""

    query: str
    intent: str = ""
    persona: str = ""
    time_context: str = ""
    negative: str = ""


@dataclass
class EvalResult:
    query_row: QueryRow
    scorer: str
    rank: int
    entity_id: str
    canonical_name: str
    score: float
    reason_codes: list[str]
    top_feature: str

    def to_csv_row(self) -> dict[str, str]:
        return {
            "query": self.query_row.query,
            "intent": self.query_row.intent,
            "persona": self.query_row.persona,
            "time_context": self.query_row.time_context,
            "expected_entity": "",
            "rank": str(self.rank),
            "relevance": "",
            "relation_type": "",
            "reason": "",
            "negative": self.query_row.negative,
            "scorer": self.scorer,
            "entity_id": self.entity_id,
            "canonical_name": self.canonical_name,
            "score": f"{self.score:.6f}",
            "reason_codes": ",".join(self.reason_codes),
            "top_feature": self.top_feature,
            "user_relevance": "",
            "user_comment": "",
        }


@dataclass
class RunMetadata:
    gateway_url: str
    limit: int
    scorers: list[str]
    total_queries: int
    started_at: str
    finished_at: str = ""
    errors: list[dict[str, str]] = field(default_factory=list)
    per_scorer_row_counts: dict[str, int] = field(default_factory=dict)

    def to_json(self) -> str:
        return json.dumps(
            {
                "gateway_url": self.gateway_url,
                "limit": self.limit,
                "scorers": self.scorers,
                "total_queries": self.total_queries,
                "started_at": self.started_at,
                "finished_at": self.finished_at,
                "errors": self.errors,
                "per_scorer_row_counts": self.per_scorer_row_counts,
            },
            indent=2,
        )


# --------------------------------------------------------------------------
# Queries CSV
# --------------------------------------------------------------------------


def read_queries(path: Path) -> list[QueryRow]:
    """Parse queries.csv — only requires the `query` column; rest optional."""
    if not path.exists():
        raise FileNotFoundError(f"queries file not found: {path}")
    rows: list[QueryRow] = []
    with path.open(newline="", encoding="utf-8") as fh:
        reader = csv.DictReader(fh)
        if reader.fieldnames is None or "query" not in reader.fieldnames:
            raise ValueError(
                f"queries.csv must have a 'query' column; got {reader.fieldnames!r}"
            )
        for raw in reader:
            q = (raw.get("query") or "").strip()
            if not q:
                continue  # skip blank rows
            rows.append(
                QueryRow(
                    query=q,
                    intent=(raw.get("intent") or "").strip(),
                    persona=(raw.get("persona") or "").strip(),
                    time_context=(raw.get("time_context") or "").strip(),
                    negative=(raw.get("negative") or "").strip(),
                )
            )
    return rows


# --------------------------------------------------------------------------
# GraphQL client
# --------------------------------------------------------------------------


DISCOVER_QUERY = """
query Discover($input: DiscoverInput) {
  discoverTechnologies(input: $input) {
    items {
      technology { id canonicalName }
      score
      rank
      reasonCodes
      debug {
        featureValues { name value }
      }
    }
    metadata { modelVersion rankingPolicyVersion }
  }
}
""".strip()


SEARCH_QUERY = """
query Search($q: String!, $limit: Int!) {
  searchTechnologies(query: $q, limit: $limit) {
    items { technology { id canonicalName } }
  }
}
""".strip()


def resolve_seed_entities(
    gateway_url: str,
    query: str,
    *,
    limit: int = 3,
    timeout: float = DEFAULT_HTTP_TIMEOUT,
    post_fn: Callable[[str, bytes, float], dict[str, Any]] | None = None,
) -> list[str]:
    """Search for candidate seed entity IDs from a natural-language query.

    Strategy: extract the key noun by taking the first meaningful word
    (strip stop-words) and search. If the full query returns hits, use
    those; otherwise fall back to the first token. Returns up to `limit`
    entity_ids, empty list if nothing resolves.

    The eval harness uses this to convert queries like 'Redis alternative
    for caching' into a seed set [redis_id] so discoverTechnologies can
    surface alternatives rather than falling through to generic trending.
    """
    post = post_fn or _default_post
    candidates = [query]
    # Also try the first non-stopword token — for "Redis alternative ..."
    # that's "Redis" which is likely to match an entity directly.
    tokens = [
        t for t in query.replace(",", " ").split()
        if t.lower() not in {
            "the", "a", "an", "for", "to", "of", "in", "on", "with", "and",
            "or", "what", "who", "did", "does", "is", "was", "were", "are",
            "how", "why", "when", "alternative", "alternatives", "like",
            "instead", "from", "by", "company", "creator", "created",
        }
    ]
    if tokens:
        candidates.append(tokens[0])

    for q_attempt in candidates:
        body = json.dumps(
            {"query": SEARCH_QUERY, "variables": {"q": q_attempt, "limit": limit}}
        ).encode("utf-8")
        try:
            payload = post(gateway_url, body, timeout)
        except Exception:  # noqa: BLE001
            continue
        if not isinstance(payload, dict) or payload.get("errors"):
            continue
        items = (
            (payload.get("data") or {}).get("searchTechnologies") or {}
        ).get("items") or []
        ids = [
            (it.get("technology") or {}).get("id")
            for it in items
            if (it.get("technology") or {}).get("id")
        ]
        if ids:
            return ids[:limit]
    return []


class GraphQLError(RuntimeError):
    pass


def _default_post(url: str, body: bytes, timeout: float) -> dict[str, Any]:
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:  # noqa: S310 (explicit URL)
        return json.loads(resp.read())


def call_discover(
    gateway_url: str,
    query: str,
    scorer: str,
    limit: int,
    *,
    surface: str = "discover",
    timeout: float = DEFAULT_HTTP_TIMEOUT,
    post_fn: Callable[[str, bytes, float], dict[str, Any]] = _default_post,
) -> list[dict[str, Any]]:
    """Fire one discoverTechnologies call and return items list.

    Raises GraphQLError on any transport/HTTP error or GraphQL-level errors.
    """
    # Resolve seed entity IDs from the query text. Without this, the
    # recommendation service falls through to generic trending for
    # intents like "Redis alternative" — the natural-language `query`
    # field is not used to seed candidates on the server side.
    seed_ids = resolve_seed_entities(
        gateway_url, query, limit=3, timeout=timeout, post_fn=post_fn,
    )
    input_payload = {
        "query": query,
        "limit": limit,
        "debug": True,
        "surface": surface,
        "scorer": scorer,
    }
    if seed_ids:
        input_payload["entityIds"] = seed_ids
    variables = {"input": input_payload}
    body = json.dumps({"query": DISCOVER_QUERY, "variables": variables}).encode(
        "utf-8"
    )
    try:
        payload = post_fn(gateway_url, body, timeout)
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        raise GraphQLError(f"transport error: {exc}") from exc
    if not isinstance(payload, dict):
        raise GraphQLError(f"unexpected response type: {type(payload).__name__}")
    if payload.get("errors"):
        raise GraphQLError(f"graphql errors: {payload['errors']}")
    data = payload.get("data") or {}
    disc = data.get("discoverTechnologies") or {}
    items = disc.get("items") or []
    return items


# --------------------------------------------------------------------------
# Result extraction
# --------------------------------------------------------------------------


def _top_feature(feature_values: list[dict[str, Any]] | None) -> str:
    """Return "name=value" of the feature with the largest |value|.

    When debug is off or feature_values is empty, returns "". Values are
    floats already in [0, 1] for most features; we pick by absolute value so
    negative-weight features (if any) still surface.
    """
    if not feature_values:
        return ""
    best: dict[str, Any] | None = None
    best_mag = -1.0
    for fv in feature_values:
        try:
            mag = abs(float(fv.get("value") or 0.0))
        except (TypeError, ValueError):
            continue
        if mag > best_mag:
            best_mag = mag
            best = fv
    if best is None:
        return ""
    name = str(best.get("name") or "")
    try:
        val = float(best.get("value") or 0.0)
    except (TypeError, ValueError):
        val = 0.0
    if not name:
        return ""
    return f"{name}={val:.4f}"


def items_to_eval_results(
    items: list[dict[str, Any]],
    query_row: QueryRow,
    scorer: str,
) -> list[EvalResult]:
    out: list[EvalResult] = []
    for item in items:
        tech = item.get("technology") or {}
        entity_id = str(tech.get("id") or "")
        canonical = str(tech.get("canonicalName") or "")
        try:
            score = float(item.get("score") or 0.0)
        except (TypeError, ValueError):
            score = 0.0
        try:
            rank = int(item.get("rank") or 0)
        except (TypeError, ValueError):
            rank = 0
        reason_codes = [str(r) for r in (item.get("reasonCodes") or [])]
        debug = item.get("debug") or {}
        top_feat = _top_feature(debug.get("featureValues"))
        out.append(
            EvalResult(
                query_row=query_row,
                scorer=scorer,
                rank=rank,
                entity_id=entity_id,
                canonical_name=canonical,
                score=score,
                reason_codes=reason_codes,
                top_feature=top_feat,
            )
        )
    return out


# --------------------------------------------------------------------------
# CSV output
# --------------------------------------------------------------------------


def write_csv(path: Path, rows: list[EvalResult]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as fh:
        writer = csv.DictWriter(fh, fieldnames=CSV_COLUMNS)
        writer.writeheader()
        for r in rows:
            writer.writerow(r.to_csv_row())


SCORER_FILENAME_MAP = {
    "active": "active.csv",
    "shadow": "shadow.csv",
    "baseline-linear": "baseline.csv",
    # Fallbacks for any other pinned model_id: map to a safe filename.
}


def _scorer_filename(scorer: str) -> str:
    return SCORER_FILENAME_MAP.get(scorer, f"{scorer}.csv")


# --------------------------------------------------------------------------
# Orchestration
# --------------------------------------------------------------------------


def run_eval(
    queries: list[QueryRow],
    *,
    output_dir: Path,
    gateway_url: str,
    scorers: list[str],
    limit: int,
    throttle_sec: float = DEFAULT_THROTTLE_SEC,
    surface: str = "discover",
    post_fn: Callable[[str, bytes, float], dict[str, Any]] = _default_post,
    sleep_fn: Callable[[float], None] = time.sleep,
) -> RunMetadata:
    """Run the eval matrix. Returns RunMetadata; writes CSVs to output_dir."""
    started_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    meta = RunMetadata(
        gateway_url=gateway_url,
        limit=limit,
        scorers=list(scorers),
        total_queries=len(queries),
        started_at=started_at,
    )

    per_scorer: dict[str, list[EvalResult]] = {s: [] for s in scorers}
    combined: list[EvalResult] = []

    first_call = True
    for query_row in queries:
        for scorer in scorers:
            if not first_call and throttle_sec > 0:
                sleep_fn(throttle_sec)
            first_call = False
            try:
                items = call_discover(
                    gateway_url,
                    query_row.query,
                    scorer,
                    limit,
                    surface=surface,
                    post_fn=post_fn,
                )
            except GraphQLError as exc:
                LOG.warning(
                    "eval call failed: query=%r scorer=%s err=%s",
                    query_row.query,
                    scorer,
                    exc,
                )
                meta.errors.append(
                    {
                        "query": query_row.query,
                        "scorer": scorer,
                        "error": str(exc),
                    }
                )
                continue
            results = items_to_eval_results(items, query_row, scorer)
            per_scorer[scorer].extend(results)
            combined.extend(results)

    # Emit per-scorer CSVs (even empty ones — caller can see 0-row outputs).
    output_dir.mkdir(parents=True, exist_ok=True)
    for scorer, rows in per_scorer.items():
        write_csv(output_dir / _scorer_filename(scorer), rows)
        meta.per_scorer_row_counts[scorer] = len(rows)

    write_csv(output_dir / "combined.csv", combined)
    meta.per_scorer_row_counts["combined"] = len(combined)
    meta.finished_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    (output_dir / "metadata.json").write_text(meta.to_json())
    return meta


# --------------------------------------------------------------------------
# CLI
# --------------------------------------------------------------------------


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Run multi-slice eval against alpha GraphQL")
    p.add_argument(
        "--queries",
        type=Path,
        required=True,
        help="Path to queries.csv (header: query,intent,persona,time_context,negative)",
    )
    p.add_argument(
        "--output",
        type=Path,
        required=True,
        help="Directory to write {active,shadow,baseline,combined}.csv + metadata.json",
    )
    p.add_argument(
        "--gateway-url",
        default="http://192.168.10.133:30080/graphql",
        help="GraphQL endpoint (default: alpha cluster)",
    )
    p.add_argument(
        "--limit",
        type=int,
        default=20,
        help="per-query item limit (default: 20)",
    )
    p.add_argument(
        "--scorers",
        default=",".join(DEFAULT_SCORERS),
        help=f"comma-separated scorers (default: {','.join(DEFAULT_SCORERS)})",
    )
    p.add_argument(
        "--surface",
        default="discover",
        help="discoverTechnologies surface (default: discover)",
    )
    p.add_argument(
        "--throttle-sec",
        type=float,
        default=DEFAULT_THROTTLE_SEC,
        help=f"delay between HTTP calls in seconds (default: {DEFAULT_THROTTLE_SEC})",
    )
    p.add_argument(
        "--log-level",
        default="INFO",
        help="logging level (default: INFO)",
    )
    return p.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    logging.basicConfig(
        level=getattr(logging, args.log_level.upper(), logging.INFO),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    queries = read_queries(args.queries)
    if not queries:
        LOG.warning("no queries in %s — writing empty outputs", args.queries)
    scorers = [s.strip() for s in args.scorers.split(",") if s.strip()]
    if not scorers:
        LOG.error("no scorers given")
        return 2
    meta = run_eval(
        queries,
        output_dir=args.output,
        gateway_url=args.gateway_url,
        scorers=scorers,
        limit=args.limit,
        throttle_sec=args.throttle_sec,
        surface=args.surface,
    )
    LOG.info(
        "eval finished: queries=%d scorers=%s errors=%d combined_rows=%d",
        meta.total_queries,
        ",".join(meta.scorers),
        len(meta.errors),
        meta.per_scorer_row_counts.get("combined", 0),
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
