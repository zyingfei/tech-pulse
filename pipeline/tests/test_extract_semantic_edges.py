"""Unit tests for extract_semantic_edges.

These tests drive a fake ``psycopg2`` connection so we exercise the control
flow (threshold filter, self-edge guard, 300k cap, graceful no-op when the
embedding table is empty) without needing a live Postgres.

The SQL shape is covered by a separate test that inspects
``build_select_sql`` rather than trying to run it against a mock DB — unit
tests can verify structure; the round-trip against pgvector is a tier-3
concern.
"""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import extract_semantic_edges as ese  # noqa: E402


# ---------------------------------------------------------------------------
# Fake connection
# ---------------------------------------------------------------------------


class _FakeCursor:
    """Minimal cursor that satisfies both the plain and server-side code paths.

    Each cursor shares a queue owned by the parent ``_FakeConn`` — every
    ``execute()`` pops one entry. Entries:

      * ``{"fetchone": row}`` — ``fetchone()`` yields ``row``.
      * ``{"fetchall": rows}`` — ``fetchall()`` yields ``rows``.
      * ``{"iter": rows}`` — iterating the cursor yields ``rows`` (the
        server-side SELECT path in ``run()``).
      * ``{"passthrough": None}`` — for ``execute_values``-style calls
        where we don't need to return anything.
    """

    def __init__(self, conn: "_FakeConn"):
        self._conn = conn
        self._next: dict | None = None
        self.itersize = 0
        # psycopg2's ``execute_values`` reaches through ``cur.connection``
        # to the underlying pq connection for server-side prepare; expose it.
        self.connection = conn

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def execute(self, sql, params=None):
        self._conn.executes.append((sql, params))
        if self._conn.script:
            self._next = self._conn.script.pop(0)
        else:
            self._next = {"passthrough": None}

    def fetchone(self):
        if self._next and "fetchone" in self._next:
            return self._next["fetchone"]
        return None

    def fetchall(self):
        if self._next and "fetchall" in self._next:
            return self._next["fetchall"]
        return []

    def __iter__(self):
        if self._next and "iter" in self._next:
            return iter(self._next["iter"])
        return iter([])

    def mogrify(self, sql, params):
        # Used by ``execute_values`` to render a row template.
        return b"(mogrified)"


class _FakeConn:
    def __init__(self, script: list[dict]):
        self.script: list[dict] = list(script)
        self.executes: list = []
        self.executemany: list = []
        self.commits = 0
        # psycopg2 ``execute_values`` reads cur.connection.encoding to know
        # how to encode the generated SQL fragment. UTF8 works in both py3
        # and the driver's internal encoding table.
        self.encoding = "UTF8"

    def cursor(self, *args, **kwargs):
        return _FakeCursor(self)

    def commit(self):
        self.commits += 1

    def close(self):
        pass


# ---------------------------------------------------------------------------
# Pure helpers
# ---------------------------------------------------------------------------


class TestBuildSelectSQL:
    def test_contains_lateral_join_and_limit(self):
        sql = ese.build_select_sql(top_k=10, threshold=0.7, filter_suppressed=False)
        # Core shape expected by the plan
        assert "CROSS JOIN LATERAL" in sql
        assert "LIMIT 10" in sql
        assert "ORDER BY e1.embedding <=> e2.embedding" in sql
        # Self-edge guard in the SQL
        assert "t2.id <> t1.id" in sql
        # Threshold bound as a parameter, not interpolated
        assert ">= %s" in sql
        # No suppressed_at filter when filter_suppressed is False
        assert "suppressed_at" not in sql

    def test_filter_suppressed_adds_predicate(self):
        sql = ese.build_select_sql(top_k=10, threshold=0.7, filter_suppressed=True)
        assert "t1.suppressed_at IS NULL" in sql
        assert "t2.suppressed_at IS NULL" in sql

    def test_top_k_is_interpolated(self):
        sql = ese.build_select_sql(top_k=5, threshold=0.5, filter_suppressed=False)
        assert "LIMIT 5" in sql


def _sql_text(executed_entry) -> str:
    """``execute_values`` encodes its SQL as bytes before calling ``execute``;
    decode for string comparison in assertions."""
    sql = executed_entry[0]
    if isinstance(sql, (bytes, bytearray)):
        return sql.decode("utf-8", errors="replace")
    return sql


class TestUpsertSemanticEdges:
    def test_upsert_uses_greatest_on_conflict(self):
        conn = _FakeConn([{"passthrough": None}, {"passthrough": None}])
        rows = [("a", "b", 0.8), ("a", "c", 0.9)]
        written = ese.upsert_semantic_edges(conn, iter(rows), batch_size=1000)
        assert written == 2
        assert conn.commits == 1
        sql = _sql_text(conn.executes[0])
        assert "INSERT INTO tech_adjacency" in sql
        assert "ON CONFLICT" in sql
        assert "GREATEST(tech_adjacency.weight, EXCLUDED.weight)" in sql

    def test_batches_honour_batch_size(self):
        # 5 rows with batch_size=2 → 3 flushes (2 + 2 + 1)
        conn = _FakeConn([{"passthrough": None}] * 3)
        rows = [(f"f{i}", f"t{i}", 0.75) for i in range(5)]
        written = ese.upsert_semantic_edges(conn, iter(rows), batch_size=2)
        assert written == 5
        assert conn.commits == 3
        assert len(conn.executes) == 3

    def test_empty_iterable_does_nothing(self):
        conn = _FakeConn([])
        written = ese.upsert_semantic_edges(conn, iter([]), batch_size=1000)
        assert written == 0
        assert conn.commits == 0
        assert conn.executes == []


# ---------------------------------------------------------------------------
# run() — the main control flow
# ---------------------------------------------------------------------------


def _count_script(n: int) -> dict:
    """Shorthand for a COUNT(*) fetchone result."""
    return {"fetchone": (n,)}


class TestRun:
    def test_empty_embedding_table_is_noop(self, capsys):
        """No embeddings → log and return 0 without raising."""
        conn = _FakeConn([_count_script(0)])
        result = ese.run(
            conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=False,
        )
        assert result == 0
        # No inserts ran, no commits
        assert conn.commits == 0
        # Only the COUNT(*) query was issued
        assert len(conn.executes) == 1
        captured = capsys.readouterr()
        assert "empty" in captured.out.lower()

    def test_cap_enforced_when_upper_bound_exceeds_max_rows(self):
        """n_embeddings * top_k > max_rows → refuse to run."""
        # 31_000 embeddings * K=10 = 310_000 > 300_000 cap → RuntimeError
        conn = _FakeConn([_count_script(31_000)])
        with pytest.raises(RuntimeError, match="exceeds hard cap"):
            ese.run(
                conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=False,
            )

    def test_cap_not_tripped_at_boundary(self):
        """n_embeddings * top_k == max_rows → allowed (strictly greater cap)."""
        conn = _FakeConn([
            _count_script(30_000),            # count_embeddings
            {"fetchone": None},               # has_suppressed_at_column: not present
            {"iter": []},                     # server-side SELECT — no rows
        ])
        # Exactly equal — should not raise.
        result = ese.run(
            conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=False,
        )
        assert result == 0

    def test_invalid_top_k_raises(self):
        conn = _FakeConn([])
        with pytest.raises(ValueError, match="top_k"):
            ese.run(conn, top_k=0, threshold=0.7, max_rows=300_000)

    def test_invalid_threshold_raises(self):
        conn = _FakeConn([])
        with pytest.raises(ValueError, match="threshold"):
            ese.run(conn, top_k=10, threshold=1.5, max_rows=300_000)

    def test_upserts_filter_self_edges_and_subthreshold(self):
        """Even if the SQL somehow returned a self-edge or sub-threshold row,
        the Python defensive filter drops them before upsert.
        """
        # Server cursor yields: self-edge, sub-threshold, two valid rows.
        rows_from_db = [
            ("a", "a", 0.95),   # self-edge → dropped
            ("a", "b", 0.65),   # sub-threshold (we set 0.7) → dropped
            ("a", "c", 0.80),   # kept
            ("b", "c", 0.75),   # kept
        ]
        conn = _FakeConn([
            _count_script(10),
            {"fetchone": None},        # suppressed_at not present
            {"iter": rows_from_db},    # server-side SELECT
            {"passthrough": None},     # upsert batch
        ])
        written = ese.run(
            conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=False,
        )
        assert written == 2
        # Verify the INSERT was actually called and carried only the valid pairs.
        inserts = [e for e in conn.executes if "INSERT INTO tech_adjacency" in _sql_text(e)]
        assert len(inserts) == 1

    def test_dry_run_does_not_upsert(self, capsys):
        conn = _FakeConn([
            _count_script(5),
            {"fetchone": None},  # suppressed_at not present
        ])
        result = ese.run(
            conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=True,
        )
        assert result == 0
        assert conn.commits == 0
        inserts = [e for e in conn.executes if "INSERT INTO tech_adjacency" in _sql_text(e)]
        assert inserts == []
        captured = capsys.readouterr()
        assert "dry-run" in captured.out.lower()

    def test_suppressed_at_branch_is_taken_when_column_exists(self, capsys):
        """When ``technology.suppressed_at`` exists, SQL includes the filter."""
        conn = _FakeConn([
            _count_script(5),
            {"fetchone": (1,)},  # suppressed_at IS present
            {"iter": []},        # server-side SELECT — no rows
        ])
        ese.run(conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=False)
        # Find the SELECT that hit the server cursor.
        selects = [
            e for e in conn.executes
            if "CROSS JOIN LATERAL" in e[0]
        ]
        assert len(selects) == 1
        assert "t1.suppressed_at IS NULL" in selects[0][0]
        assert "t2.suppressed_at IS NULL" in selects[0][0]

    def test_suppressed_at_branch_skipped_when_column_missing(self):
        conn = _FakeConn([
            _count_script(5),
            {"fetchone": None},  # absent
            {"iter": []},
        ])
        ese.run(conn, top_k=10, threshold=0.7, max_rows=300_000, dry_run=False)
        selects = [
            e for e in conn.executes
            if "CROSS JOIN LATERAL" in e[0]
        ]
        assert len(selects) == 1
        assert "suppressed_at" not in selects[0][0]


# ---------------------------------------------------------------------------
# Environment parsing
# ---------------------------------------------------------------------------


class TestEnvParsing:
    def test_env_int_default(self, monkeypatch):
        monkeypatch.delenv("SEMANTIC_EDGE_TOP_K", raising=False)
        assert ese._env_int("SEMANTIC_EDGE_TOP_K", 10) == 10

    def test_env_int_override(self, monkeypatch):
        monkeypatch.setenv("SEMANTIC_EDGE_TOP_K", "5")
        assert ese._env_int("SEMANTIC_EDGE_TOP_K", 10) == 5

    def test_env_int_bad_value_raises(self, monkeypatch):
        monkeypatch.setenv("SEMANTIC_EDGE_TOP_K", "not-an-int")
        with pytest.raises(ValueError):
            ese._env_int("SEMANTIC_EDGE_TOP_K", 10)

    def test_env_float_override(self, monkeypatch):
        monkeypatch.setenv("SEMANTIC_EDGE_THRESHOLD", "0.85")
        assert ese._env_float("SEMANTIC_EDGE_THRESHOLD", 0.7) == 0.85


# ---------------------------------------------------------------------------
# main() — exit codes
# ---------------------------------------------------------------------------


class TestMain:
    def test_main_empty_embeddings_returns_zero(self, monkeypatch):
        """Integration: main() with empty embeddings exits 0 (graceful no-op)."""
        conn = _FakeConn([_count_script(0)])
        monkeypatch.setattr(ese.psycopg2, "connect", lambda url: conn)
        rc = ese.main(["--db-url", "postgresql://unused"])
        assert rc == 0

    def test_main_cap_exceeded_returns_nonzero(self, monkeypatch):
        conn = _FakeConn([_count_script(1_000_000)])
        monkeypatch.setattr(ese.psycopg2, "connect", lambda url: conn)
        rc = ese.main([
            "--db-url", "postgresql://unused",
            "--top-k", "10",
            "--max-rows", "300000",
        ])
        assert rc == 2

    def test_main_connect_failure_returns_one(self, monkeypatch):
        def _boom(url):
            raise OSError("refused")
        monkeypatch.setattr(ese.psycopg2, "connect", _boom)
        rc = ese.main(["--db-url", "postgresql://dead"])
        assert rc == 1


# ---------------------------------------------------------------------------
# Prefect pipeline integration — stage plumbing
# ---------------------------------------------------------------------------


class TestPrefectEnrichStage:
    """The new ``enrich`` stage must be in KNOWN_STAGES, default-active,
    and contain the Extract Semantic Edges step between load and features.
    """

    def _reload_pipeline(self):
        # Ensure a fresh import in case other tests mutated module state.
        import importlib

        sys.path.insert(
            0, str(Path(__file__).resolve().parents[1] / "src")
        )
        import prefect_pipeline
        importlib.reload(prefect_pipeline)
        return prefect_pipeline

    def test_enrich_in_known_stages(self):
        pp = self._reload_pipeline()
        assert "enrich" in pp.KNOWN_STAGES

    def test_enrich_runs_between_load_and_features(self):
        pp = self._reload_pipeline()
        stages = list(pp.KNOWN_STAGES)
        assert stages.index("load") < stages.index("enrich") < stages.index("features")

    def test_extract_semantic_edges_step_present_by_default(self, monkeypatch):
        pp = self._reload_pipeline()
        for k in (
            "PIPELINE_STAGES",
            "PIPELINE_RUN_SPEC_JSON",
            "HF_TOKEN",
            "TECHPULSE_CORPUS_PROFILE",
        ):
            monkeypatch.delenv(k, raising=False)
        monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        steps, _ = pp.build_pipeline_plan()
        enrich_steps = [s for s in steps if s.stage == "enrich"]
        # enrich stage: Enrich Alias Metadata + Extract Semantic Edges +
        # Cleanup Phantom Entities (dry-run) + Cleanup Phantom Entities
        # (confirm). The cleanup script's safety gate requires a dry-run
        # CSV before --confirm, so we split it into two pipeline steps.
        assert len(enrich_steps) == 4
        step_names = {s.name for s in enrich_steps}
        assert "Enrich Alias Metadata" in step_names
        assert "Extract Semantic Edges" in step_names
        assert "Cleanup Phantom Entities (dry-run)" in step_names
        assert "Cleanup Phantom Entities (confirm)" in step_names
        semantic = next(s for s in enrich_steps if s.name == "Extract Semantic Edges")
        assert semantic.script == "pipeline/src/extract_semantic_edges.py"

    def test_enrich_skipped_when_not_in_active_stages(self, monkeypatch):
        pp = self._reload_pipeline()
        for k in ("PIPELINE_RUN_SPEC_JSON",):
            monkeypatch.delenv(k, raising=False)
        monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        monkeypatch.setenv("PIPELINE_STAGES", "load")
        steps, skip_messages = pp.build_pipeline_plan()
        enrich_steps = [s for s in steps if s.stage == "enrich"]
        assert enrich_steps == []
        assert any("Extract Semantic Edges" in m for m in skip_messages)
