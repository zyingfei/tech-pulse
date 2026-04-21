"""Unit tests for load_postgres.cleanup_stale_entities."""

from __future__ import annotations

import sys
from pathlib import Path
from unittest.mock import MagicMock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from load_postgres import cleanup_stale_entities  # noqa: E402


def _mock_conn(existing_ids: list[str]):
    """Return a conn whose SELECT id FROM technology returns existing_ids."""
    cursor = MagicMock()
    cursor.fetchall.return_value = [(i,) for i in existing_ids]
    # rowcount approximates the DELETE count — the cleanup uses it for reporting.
    cursor.rowcount = 0
    conn = MagicMock()
    conn.cursor.return_value.__enter__ = lambda s: cursor
    conn.cursor.return_value.__exit__ = MagicMock(return_value=False)
    return conn, cursor


class TestCleanupStaleEntities:
    def test_removes_only_stale_ids(self):
        conn, cursor = _mock_conn(["e1", "e2", "e3", "e4"])
        current = {"e2", "e4"}

        cleanup_stale_entities(conn, current)

        # Two SQL calls: SELECT, then DELETE with the stale IDs
        calls = [c.args for c in cursor.execute.call_args_list]
        assert len(calls) == 2
        select_sql = calls[0][0]
        assert "SELECT id FROM technology" in select_sql

        delete_sql, params = calls[1]
        assert "DELETE FROM technology" in delete_sql
        stale_arg = params[0]
        assert set(stale_arg) == {"e1", "e3"}

    def test_no_op_when_nothing_stale(self):
        conn, cursor = _mock_conn(["e1", "e2"])
        current = {"e1", "e2"}

        cleanup_stale_entities(conn, current)

        # Only the SELECT should fire; no DELETE
        calls = [c.args for c in cursor.execute.call_args_list]
        assert len(calls) == 1
        assert "SELECT id FROM technology" in calls[0][0]

    def test_keeps_ids_that_are_new_and_in_current(self):
        """A brand-new ID appears in `current` but not `existing` — cleanup should not error."""
        conn, cursor = _mock_conn(["e1"])
        current = {"e1", "e2"}

        cleanup_stale_entities(conn, current)

        calls = [c.args for c in cursor.execute.call_args_list]
        # Only SELECT — e1 is current, e2 is new so nothing to delete.
        assert len(calls) == 1

    def test_batches_large_stale_sets(self):
        """Chunking: 15k stale IDs should dispatch across multiple DELETEs."""
        stale_ids = [f"stale-{i}" for i in range(15000)]
        conn, cursor = _mock_conn(stale_ids + ["keep-1"])
        current = {"keep-1"}

        cleanup_stale_entities(conn, current)

        calls = [c.args for c in cursor.execute.call_args_list]
        # 1 SELECT + ceil(15000/5000) = 3 DELETEs
        assert len(calls) == 4
        total_deleted = sum(len(c[1][0]) for c in calls[1:])
        assert total_deleted == 15000
