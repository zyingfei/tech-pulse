"""Unit tests for run_eval_queries.py.

Fully offline — a local ``post_fn`` replaces the GraphQL HTTP call so tests
run without alpha or any network.
"""

from __future__ import annotations

import csv
import json
import sys
from pathlib import Path
from typing import Any

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from run_eval_queries import (  # noqa: E402
    CSV_COLUMNS,
    GraphQLError,
    QueryRow,
    _top_feature,
    call_discover,
    items_to_eval_results,
    read_queries,
    run_eval,
)


# --------------------------------------------------------------------------
# Fixtures
# --------------------------------------------------------------------------


def _mock_item(entity_id: str, canonical: str, rank: int, score: float) -> dict[str, Any]:
    return {
        "technology": {"id": entity_id, "canonicalName": canonical},
        "score": score,
        "rank": rank,
        "reasonCodes": ["popular", "trending"],
        "debug": {
            "featureValues": [
                {"name": "growth_score", "value": 0.92},
                {"name": "pagerank", "value": 0.13},
                {"name": "bridge_score", "value": 0.001},
            ]
        },
    }


def _mock_payload(items: list[dict[str, Any]]) -> dict[str, Any]:
    return {
        "data": {
            "discoverTechnologies": {
                "items": items,
                "metadata": {
                    "modelVersion": "baseline-linear",
                    "rankingPolicyVersion": "discover-v1",
                },
            }
        }
    }


def _make_post_fn(
    per_query_items: dict[str, list[dict[str, Any]]],
    per_scorer_error: dict[str, str] | None = None,
):
    """Build a post_fn that reads the input body and returns canned items.

    - ``per_query_items`` maps query string → items list.
    - ``per_scorer_error`` maps scorer → error message. If present, that
      scorer raises GraphQLError.
    """
    calls: list[dict[str, Any]] = []
    per_scorer_error = per_scorer_error or {}

    def post_fn(url: str, body: bytes, timeout: float) -> dict[str, Any]:
        payload = json.loads(body.decode())
        variables = payload.get("variables", {})
        inp = variables.get("input", {})
        q = inp.get("query", "")
        scorer = inp.get("scorer", "")
        calls.append({"url": url, "query": q, "scorer": scorer, "input": inp})
        if scorer in per_scorer_error:
            # simulate GraphQL error payload (call_discover raises)
            return {"errors": [{"message": per_scorer_error[scorer]}]}
        items = per_query_items.get(q, [])
        return _mock_payload(items)

    post_fn.calls = calls  # type: ignore[attr-defined]
    return post_fn


# --------------------------------------------------------------------------
# read_queries
# --------------------------------------------------------------------------


class TestReadQueries:
    def test_parses_rows(self, tmp_path: Path):
        csv_path = tmp_path / "queries.csv"
        csv_path.write_text(
            "query,intent,persona,time_context,negative\n"
            "redis alternative,alternative,backend,current,react\n"
            "new databases 2026,trend,data,2026,\n"
        )
        rows = read_queries(csv_path)
        assert len(rows) == 2
        assert rows[0].query == "redis alternative"
        assert rows[0].intent == "alternative"
        assert rows[0].negative == "react"
        assert rows[1].query == "new databases 2026"

    def test_skips_blank_query_rows(self, tmp_path: Path):
        csv_path = tmp_path / "queries.csv"
        csv_path.write_text(
            "query,intent,persona,time_context,negative\n"
            ",trend,data,,\n"
            "kubernetes alternatives,trend,devops,,\n"
        )
        rows = read_queries(csv_path)
        assert len(rows) == 1
        assert rows[0].query == "kubernetes alternatives"

    def test_empty_file(self, tmp_path: Path):
        csv_path = tmp_path / "queries.csv"
        csv_path.write_text("query,intent,persona,time_context,negative\n")
        assert read_queries(csv_path) == []

    def test_missing_file_raises(self, tmp_path: Path):
        with pytest.raises(FileNotFoundError):
            read_queries(tmp_path / "nonexistent.csv")

    def test_missing_query_column_raises(self, tmp_path: Path):
        csv_path = tmp_path / "queries.csv"
        csv_path.write_text("intent,persona\nfoo,bar\n")
        with pytest.raises(ValueError, match="query"):
            read_queries(csv_path)


# --------------------------------------------------------------------------
# _top_feature
# --------------------------------------------------------------------------


class TestTopFeature:
    def test_picks_largest_magnitude(self):
        fvs = [
            {"name": "a", "value": 0.2},
            {"name": "b", "value": 0.95},
            {"name": "c", "value": 0.4},
        ]
        assert _top_feature(fvs) == "b=0.9500"

    def test_picks_largest_abs_with_negatives(self):
        fvs = [
            {"name": "a", "value": 0.2},
            {"name": "b", "value": -0.87},
        ]
        assert _top_feature(fvs) == "b=-0.8700"

    def test_empty_returns_empty_string(self):
        assert _top_feature([]) == ""
        assert _top_feature(None) == ""

    def test_handles_missing_value(self):
        fvs = [{"name": "a"}, {"name": "b", "value": 0.1}]
        assert _top_feature(fvs) == "b=0.1000"


# --------------------------------------------------------------------------
# items_to_eval_results
# --------------------------------------------------------------------------


class TestItemsToEvalResults:
    def test_maps_items_with_debug(self):
        query_row = QueryRow(query="rust", intent="trend", persona="backend")
        items = [_mock_item("u-1", "Rust", 1, 0.9)]
        results = items_to_eval_results(items, query_row, "active")
        assert len(results) == 1
        r = results[0]
        assert r.scorer == "active"
        assert r.rank == 1
        assert r.entity_id == "u-1"
        assert r.canonical_name == "Rust"
        assert r.score == pytest.approx(0.9)
        assert r.reason_codes == ["popular", "trending"]
        assert r.top_feature == "growth_score=0.9200"

    def test_handles_missing_debug(self):
        query_row = QueryRow(query="x")
        items = [
            {
                "technology": {"id": "u-1", "canonicalName": "X"},
                "score": 0.5,
                "rank": 1,
                "reasonCodes": [],
            }
        ]
        results = items_to_eval_results(items, query_row, "shadow")
        assert results[0].top_feature == ""


# --------------------------------------------------------------------------
# call_discover
# --------------------------------------------------------------------------


class TestCallDiscover:
    def test_returns_items(self):
        post = _make_post_fn({"q1": [_mock_item("u1", "T1", 1, 0.5)]})
        items = call_discover(
            "http://x", "q1", "active", 5, post_fn=post
        )
        assert len(items) == 1
        assert items[0]["technology"]["canonicalName"] == "T1"
        # The client now does search→discover. The discover call is the
        # one carrying scorer/limit/debug — find it (may not be calls[0]
        # because resolve_seed_entities fires search first).
        discover_calls = [
            c for c in post.calls  # type: ignore[attr-defined]
            if c.get("scorer")
        ]
        assert discover_calls, "no discover call captured"
        assert discover_calls[-1]["scorer"] == "active"
        assert discover_calls[-1]["input"]["limit"] == 5
        assert discover_calls[-1]["input"]["debug"] is True

    def test_raises_on_graphql_error(self):
        post = _make_post_fn({}, per_scorer_error={"active": "boom"})
        with pytest.raises(GraphQLError, match="boom"):
            call_discover("http://x", "q1", "active", 5, post_fn=post)

    def test_raises_on_transport_error(self):
        import urllib.error

        def bad_post(url, body, timeout):
            raise urllib.error.URLError("conn refused")

        with pytest.raises(GraphQLError, match="transport error"):
            call_discover("http://x", "q1", "active", 5, post_fn=bad_post)


# --------------------------------------------------------------------------
# run_eval — the orchestrator
# --------------------------------------------------------------------------


def _read_csv(path: Path) -> tuple[list[str], list[dict[str, str]]]:
    with path.open(encoding="utf-8") as fh:
        reader = csv.DictReader(fh)
        return list(reader.fieldnames or []), list(reader)


class TestRunEval:
    def test_emits_per_scorer_and_combined_csvs(self, tmp_path: Path):
        queries = [
            QueryRow(query="q1", intent="trend", persona="backend"),
            QueryRow(query="q2", intent="alternative", persona="data"),
        ]
        items_q1 = [
            _mock_item("u1", "T1", 1, 0.9),
            _mock_item("u2", "T2", 2, 0.8),
        ]
        items_q2 = [_mock_item("u3", "T3", 1, 0.7)]
        post = _make_post_fn({"q1": items_q1, "q2": items_q2})

        meta = run_eval(
            queries,
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["active", "shadow", "baseline-linear"],
            limit=5,
            throttle_sec=0.0,
            post_fn=post,
            sleep_fn=lambda _s: None,
        )

        # One file per scorer + combined + metadata
        assert (tmp_path / "active.csv").exists()
        assert (tmp_path / "shadow.csv").exists()
        assert (tmp_path / "baseline.csv").exists()
        assert (tmp_path / "combined.csv").exists()
        assert (tmp_path / "metadata.json").exists()

        # Column shape per spec
        for name in ("active.csv", "shadow.csv", "baseline.csv", "combined.csv"):
            cols, _ = _read_csv(tmp_path / name)
            assert cols == CSV_COLUMNS, name

        # Per-scorer: 2 queries × (2 + 1) items per query = 3 rows each
        _, active_rows = _read_csv(tmp_path / "active.csv")
        assert len(active_rows) == 3
        assert {r["scorer"] for r in active_rows} == {"active"}

        # Combined: 2 queries × 3 scorers × up-to-limit items = 3 scorers × 3 items = 9 rows
        _, combined_rows = _read_csv(tmp_path / "combined.csv")
        assert len(combined_rows) == 9
        assert {r["scorer"] for r in combined_rows} == {"active", "shadow", "baseline-linear"}

        # Metadata
        assert meta.total_queries == 2
        assert meta.per_scorer_row_counts["combined"] == 9
        assert meta.errors == []

    def test_ground_truth_columns_empty_in_eval_output(self, tmp_path: Path):
        """`expected_entity`/`rank`/`relevance`/`relation_type`/`reason`
        come from ground_truth.csv (joined at judge time); they MUST be
        empty in eval output so no stale expectations leak in."""
        queries = [QueryRow(query="q1", intent="trend", persona="backend")]
        post = _make_post_fn({"q1": [_mock_item("u1", "T1", 1, 0.9)]})
        run_eval(
            queries,
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["active"],
            limit=5,
            throttle_sec=0.0,
            post_fn=post,
            sleep_fn=lambda _s: None,
        )
        _, rows = _read_csv(tmp_path / "active.csv")
        assert rows[0]["expected_entity"] == ""
        assert rows[0]["relevance"] == ""
        assert rows[0]["relation_type"] == ""
        assert rows[0]["reason"] == ""
        # user_* stays empty for the judge
        assert rows[0]["user_relevance"] == ""
        assert rows[0]["user_comment"] == ""
        # But scorer-specific columns ARE populated
        assert rows[0]["scorer"] == "active"
        assert rows[0]["score"] != ""
        assert rows[0]["reason_codes"] != ""
        # `rank` IS the returned rank (not the ground-truth rank)
        assert rows[0]["rank"] == "1"

    def test_query_metadata_carried_through(self, tmp_path: Path):
        queries = [
            QueryRow(
                query="kubernetes alternatives",
                intent="trend",
                persona="devops",
                time_context="current",
                negative="vm",
            )
        ]
        post = _make_post_fn(
            {"kubernetes alternatives": [_mock_item("u1", "T1", 1, 0.5)]}
        )
        run_eval(
            queries,
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["active"],
            limit=5,
            throttle_sec=0.0,
            post_fn=post,
            sleep_fn=lambda _s: None,
        )
        _, rows = _read_csv(tmp_path / "combined.csv")
        assert rows[0]["intent"] == "trend"
        assert rows[0]["persona"] == "devops"
        assert rows[0]["time_context"] == "current"
        assert rows[0]["negative"] == "vm"

    def test_scorer_error_isolated_to_that_scorer(self, tmp_path: Path):
        queries = [QueryRow(query="q1"), QueryRow(query="q2")]
        items = [_mock_item("u1", "T1", 1, 0.5)]
        post = _make_post_fn(
            {"q1": items, "q2": items},
            per_scorer_error={"shadow": "shadow server down"},
        )
        meta = run_eval(
            queries,
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["active", "shadow", "baseline-linear"],
            limit=5,
            throttle_sec=0.0,
            post_fn=post,
            sleep_fn=lambda _s: None,
        )
        # active + baseline-linear produced rows; shadow failed on both queries.
        _, active_rows = _read_csv(tmp_path / "active.csv")
        _, shadow_rows = _read_csv(tmp_path / "shadow.csv")
        _, baseline_rows = _read_csv(tmp_path / "baseline.csv")
        assert len(active_rows) == 2
        assert len(baseline_rows) == 2
        assert len(shadow_rows) == 0  # header only — zero data rows
        # metadata.errors notes the 2 failed shadow calls
        assert len(meta.errors) == 2
        assert all(e["scorer"] == "shadow" for e in meta.errors)

    def test_empty_queries_produces_empty_outputs_no_error(self, tmp_path: Path):
        post = _make_post_fn({})
        meta = run_eval(
            [],
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["active", "shadow", "baseline-linear"],
            limit=5,
            throttle_sec=0.0,
            post_fn=post,
            sleep_fn=lambda _s: None,
        )
        # Files exist, header-only
        for name in ("active.csv", "shadow.csv", "baseline.csv", "combined.csv"):
            _, rows = _read_csv(tmp_path / name)
            assert rows == []
        assert meta.total_queries == 0
        assert meta.per_scorer_row_counts["combined"] == 0
        assert post.calls == []  # type: ignore[attr-defined]

    def test_self_throttle_invoked_between_calls(self, tmp_path: Path):
        """500ms delay between queries to be alpha-polite."""
        queries = [QueryRow(query="q1"), QueryRow(query="q2")]
        post = _make_post_fn(
            {"q1": [_mock_item("u1", "T1", 1, 0.5)], "q2": [_mock_item("u2", "T2", 1, 0.4)]}
        )
        sleep_calls: list[float] = []

        meta = run_eval(
            queries,
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["active", "shadow"],  # 2 queries × 2 scorers = 4 calls
            limit=5,
            throttle_sec=0.5,
            post_fn=post,
            sleep_fn=sleep_calls.append,
        )
        # 4 calls → 3 throttle sleeps (first call skips sleep)
        assert len(sleep_calls) == 3
        assert all(s == 0.5 for s in sleep_calls)
        assert meta.per_scorer_row_counts["combined"] == 4

    def test_custom_scorer_name_fallback_filename(self, tmp_path: Path):
        """An unusual scorer name (pinned model_id) should still get a CSV."""
        queries = [QueryRow(query="q1")]
        post = _make_post_fn({"q1": [_mock_item("u1", "T1", 1, 0.1)]})
        run_eval(
            queries,
            output_dir=tmp_path,
            gateway_url="http://x",
            scorers=["engagement-lgbm-v1"],
            limit=5,
            throttle_sec=0.0,
            post_fn=post,
            sleep_fn=lambda _s: None,
        )
        assert (tmp_path / "engagement-lgbm-v1.csv").exists()
        assert (tmp_path / "combined.csv").exists()


# --------------------------------------------------------------------------
# CSV shape sanity (keeps row shape in sync with ground_truth.csv column set)
# --------------------------------------------------------------------------


def test_csv_columns_match_spec():
    """Canonical row shape per plan D2 — change only when ground_truth.csv
    merges and prompt templates are updated together.
    """
    assert CSV_COLUMNS == [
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
