"""
Unit tests for run_feature_jobs.py.

No live database required — DB calls are mocked.
"""

from __future__ import annotations

import sys
from pathlib import Path
from unittest.mock import MagicMock

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from run_feature_jobs import load_active_feature_set_version, register_shared_snapshot, snapshot_exists


def _mock_conn(fetchone_return):
    cursor = MagicMock()
    cursor.fetchone.return_value = fetchone_return
    conn = MagicMock()
    conn.cursor.return_value.__enter__ = lambda s: cursor
    conn.cursor.return_value.__exit__ = MagicMock(return_value=False)
    return conn, cursor


class TestLoadActiveFeatureSetVersion:
    def test_returns_version_from_db(self):
        conn, _ = _mock_conn(("v2",))
        assert load_active_feature_set_version(conn) == "v2"

    def test_returns_v1_when_db_has_v1(self):
        conn, _ = _mock_conn(("v1",))
        assert load_active_feature_set_version(conn) == "v1"

    def test_raises_when_no_row(self):
        conn, _ = _mock_conn(None)
        with pytest.raises(RuntimeError, match="no 'default' row"):
            load_active_feature_set_version(conn)

    def test_queries_default_row(self):
        conn, cursor = _mock_conn(("v2",))
        load_active_feature_set_version(conn)
        sql = cursor.execute.call_args[0][0]
        assert "active_feature_set" in sql
        assert "'default'" in sql


class TestSnapshotExists:
    def test_true_when_row_found(self):
        conn, _ = _mock_conn((1,))
        assert snapshot_exists(conn, "features-20260101") is True

    def test_false_when_no_row(self):
        conn, _ = _mock_conn(None)
        assert snapshot_exists(conn, "features-20260101") is False


class TestRegisterSharedSnapshot:
    def test_inserts_with_correct_version(self):
        cursor = MagicMock()
        conn = MagicMock()
        conn.cursor.return_value.__enter__ = lambda s: cursor
        conn.cursor.return_value.__exit__ = MagicMock(return_value=False)

        register_shared_snapshot(conn, "features-20260101", "v2")

        sql, params = cursor.execute.call_args[0]
        assert "feature_snapshot" in sql
        assert params[1] == "v2"
        conn.commit.assert_called_once()
