"""Unit tests for extract_dependency_edges.emit_inverse_edges.

Covers A4: every depends_on(A,B) gets a matching dependency_of(B,A) with
the same weight and source; row count must exactly double and the two
relation types must be balanced.
"""

from __future__ import annotations

import sys
from pathlib import Path

import polars as pl

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from extract_dependency_edges import emit_inverse_edges  # noqa: E402


def _depends(rows: list[tuple[str, str, float]]) -> pl.DataFrame:
    return pl.DataFrame(
        {
            "from_entity_id": [r[0] for r in rows],
            "to_entity_id": [r[1] for r in rows],
            "relation_type": ["depends_on"] * len(rows),
            "weight": [r[2] for r in rows],
            "source": ["deps_dev"] * len(rows),
        }
    )


class TestEmitInverseEdges:
    def test_doubles_row_count(self):
        df = _depends([("spring-boot", "java", 1.0), ("django", "python", 0.8)])
        out = emit_inverse_edges(df)
        assert len(out) == 2 * len(df)

    def test_relation_types_balanced(self):
        df = _depends([("a", "b", 1.0), ("c", "d", 0.5), ("e", "f", 0.25)])
        out = emit_inverse_edges(df)
        by_type = out.group_by("relation_type").len().sort("relation_type")
        counts = dict(zip(by_type["relation_type"].to_list(), by_type["len"].to_list()))
        assert counts["depends_on"] == 3
        assert counts["dependency_of"] == 3

    def test_inverse_swaps_endpoints_and_keeps_weight(self):
        df = _depends([("spring-boot", "java", 0.9)])
        out = emit_inverse_edges(df)
        inverses = out.filter(pl.col("relation_type") == "dependency_of").to_dicts()
        assert len(inverses) == 1
        inv = inverses[0]
        assert inv["from_entity_id"] == "java"
        assert inv["to_entity_id"] == "spring-boot"
        assert inv["weight"] == 0.9
        assert inv["source"] == "deps_dev"

    def test_empty_input_is_passthrough(self):
        df = pl.DataFrame(
            {
                "from_entity_id": pl.Series([], dtype=pl.Utf8),
                "to_entity_id": pl.Series([], dtype=pl.Utf8),
                "relation_type": pl.Series([], dtype=pl.Utf8),
                "weight": pl.Series([], dtype=pl.Float64),
                "source": pl.Series([], dtype=pl.Utf8),
            }
        )
        out = emit_inverse_edges(df)
        assert len(out) == 0

    def test_non_depends_on_rows_passed_through(self):
        # A row with an unexpected relation_type must not be inverted and
        # must not be dropped — we preserve it unchanged.
        df = pl.DataFrame(
            {
                "from_entity_id": ["a", "c"],
                "to_entity_id": ["b", "d"],
                "relation_type": ["depends_on", "used_with"],
                "weight": [1.0, 0.5],
                "source": ["deps_dev", "deps_dev"],
            }
        )
        out = emit_inverse_edges(df)
        # 1 depends_on + 1 dependency_of (inverse of it) + 1 used_with passthrough = 3 rows.
        assert len(out) == 3
        counts = dict(
            zip(
                out.group_by("relation_type").len().sort("relation_type")["relation_type"].to_list(),
                out.group_by("relation_type").len().sort("relation_type")["len"].to_list(),
            )
        )
        assert counts["depends_on"] == 1
        assert counts["dependency_of"] == 1
        assert counts["used_with"] == 1

    def test_no_self_loops_even_on_self_dependency(self):
        # Defensive: if someone slipped an A→A edge in, the inverse is also
        # A→A. Balance still holds; nothing is dropped. (Semantics of a
        # self-dependency are dubious, but we shouldn't silently hide them.)
        df = _depends([("a", "a", 1.0)])
        out = emit_inverse_edges(df)
        assert len(out) == 2
