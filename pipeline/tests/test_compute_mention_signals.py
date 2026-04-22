"""Tests for compute_mention_signals.py.

Covers the snapshot-vs-trend routing added in V15:
  - upsert_trend_metrics is HN-only (never emits gh_events).
  - upsert_snapshot_signals writes to entity_snapshot_signal with the right
    source / signal_type / observed_at.
  - _parse_gh_archive_observed_at parses the URL regex and falls back to now()
    on mis-formatted inputs.
"""

from __future__ import annotations

import sys
from datetime import datetime, timezone
from pathlib import Path
from unittest.mock import MagicMock

import polars as pl
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from compute_mention_signals import (  # noqa: E402
    _parse_gh_archive_observed_at,
    upsert_snapshot_signals,
    upsert_trend_metrics,
)


def _mock_conn(live_ids: list[str]):
    """Build a MagicMock psycopg2 conn.

    The conn's cursor returns `live_ids` on SELECT id FROM technology and
    records every execute_values call for later inspection.
    """
    cursor = MagicMock()
    cursor.fetchall.return_value = [(i,) for i in live_ids]
    conn = MagicMock()
    conn.cursor.return_value.__enter__ = lambda s: cursor
    conn.cursor.return_value.__exit__ = MagicMock(return_value=False)
    return conn, cursor


def _captured_rows(cursor: MagicMock) -> list[tuple]:
    """Extract the rows passed to execute_values (second positional arg)."""
    from psycopg2.extras import execute_values as real_ev  # noqa: F401

    # execute_values is called as execute_values(cur, sql, rows, ...) — the
    # cur is self here because we patched it on the mock; we look at the mock
    # module's call_args via psycopg2.extras.execute_values import at runtime.
    # Simpler: the routes in compute_mention_signals pass the rows list in as
    # the third positional argument to psycopg2.extras.execute_values.
    # We patch that function at the module level where it's imported.
    raise NotImplementedError


class TestUpsertTrendMetricsHnOnly:
    def test_writes_hn_mentions_only(self, monkeypatch):
        """HN rows → trend_metric with metric_type='hn_mentions'; no gh_events."""
        captured: list = []

        def fake_execute_values(cur, sql, rows, *args, **kwargs):
            captured.append((sql, list(rows)))

        monkeypatch.setattr(
            "compute_mention_signals.execute_values", fake_execute_values
        )

        conn, _ = _mock_conn(["tech-a", "tech-b"])
        hn_result = pl.DataFrame(
            {
                "entity_id": ["tech-a", "tech-b"],
                "week": [datetime(2023, 6, 5), datetime(2023, 6, 5)],
                "count": [10, 20],
            }
        )

        n = upsert_trend_metrics(conn, hn_result)

        assert n == 2
        assert len(captured) == 1
        sql, rows = captured[0]
        assert "trend_metric" in sql
        assert "hn_mentions" in sql or all(r[1] == "hn_mentions" for r in rows)
        # Every row's metric_type column (index 1) is 'hn_mentions'
        metric_types = {r[1] for r in rows}
        assert metric_types == {"hn_mentions"}
        assert "gh_events" not in metric_types

    def test_filters_rows_missing_from_technology(self, monkeypatch):
        """Rows whose entity_id is not in `technology` are dropped (FK safety)."""
        captured: list = []
        monkeypatch.setattr(
            "compute_mention_signals.execute_values",
            lambda cur, sql, rows, *a, **k: captured.append(list(rows)),
        )

        conn, _ = _mock_conn(["tech-a"])  # tech-b is NOT live
        hn_result = pl.DataFrame(
            {
                "entity_id": ["tech-a", "tech-b"],
                "week": [datetime(2023, 6, 5), datetime(2023, 6, 5)],
                "count": [10, 20],
            }
        )

        n = upsert_trend_metrics(conn, hn_result)
        assert n == 1
        assert len(captured) == 1
        assert [r[0] for r in captured[0]] == ["tech-a"]

    def test_empty_hn_does_nothing(self, monkeypatch):
        captured: list = []
        monkeypatch.setattr(
            "compute_mention_signals.execute_values",
            lambda *a, **k: captured.append(a),
        )
        conn, _ = _mock_conn(["tech-a"])

        empty = pl.DataFrame(
            {
                "entity_id": pl.Series([], dtype=pl.Utf8),
                "week": pl.Series([], dtype=pl.Datetime),
                "count": pl.Series([], dtype=pl.Int64),
            }
        )
        n = upsert_trend_metrics(conn, empty)

        assert n == 0
        assert captured == []


class TestUpsertSnapshotSignals:
    def test_writes_to_entity_snapshot_signal_with_contract(self, monkeypatch):
        """GH rows → entity_snapshot_signal with the right source/signal_type/observed_at."""
        captured: list = []

        def fake_execute_values(cur, sql, rows, *args, **kwargs):
            captured.append((sql, list(rows)))

        monkeypatch.setattr(
            "compute_mention_signals.execute_values", fake_execute_values
        )

        conn, _ = _mock_conn(["tech-a", "tech-b"])
        observed_at = datetime(2025, 4, 17, 12, 0, tzinfo=timezone.utc)
        gh_result = pl.DataFrame(
            {
                "entity_id": ["tech-a", "tech-b"],
                "week": [datetime(2025, 4, 14), datetime(2025, 4, 14)],
                "count": [5, 7],
            }
        )

        n = upsert_snapshot_signals(
            conn, gh_result, observed_at=observed_at, source_run_id="run-123"
        )

        assert n == 2
        assert len(captured) == 1
        sql, rows = captured[0]
        assert "entity_snapshot_signal" in sql
        # Column order set by upsert_snapshot_signals:
        # (tech_id, source, signal_type, value, observed_at, source_run_id)
        assert {r[1] for r in rows} == {"gh_archive"}
        assert {r[2] for r in rows} == {"gh_hourly_activity"}
        assert {r[4] for r in rows} == {observed_at}
        assert {r[5] for r in rows} == {"run-123"}

    def test_no_gh_events_in_snapshot_path(self, monkeypatch):
        """Snapshot SQL never mentions the retired 'gh_events' metric_type."""
        captured: list = []
        monkeypatch.setattr(
            "compute_mention_signals.execute_values",
            lambda cur, sql, rows, *a, **k: captured.append((sql, list(rows))),
        )
        conn, _ = _mock_conn(["tech-a"])
        gh_result = pl.DataFrame(
            {
                "entity_id": ["tech-a"],
                "week": [datetime(2025, 4, 14)],
                "count": [3],
            }
        )
        upsert_snapshot_signals(
            conn,
            gh_result,
            observed_at=datetime(2025, 4, 17, 12, tzinfo=timezone.utc),
            source_run_id=None,
        )
        sql = captured[0][0]
        assert "gh_events" not in sql
        assert "trend_metric" not in sql

    def test_empty_gh_does_nothing(self, monkeypatch):
        called: list = []
        monkeypatch.setattr(
            "compute_mention_signals.execute_values",
            lambda *a, **k: called.append(a),
        )
        conn, _ = _mock_conn(["tech-a"])
        empty = pl.DataFrame(
            {
                "entity_id": pl.Series([], dtype=pl.Utf8),
                "week": pl.Series([], dtype=pl.Datetime),
                "count": pl.Series([], dtype=pl.Int64),
            }
        )
        n = upsert_snapshot_signals(
            conn,
            empty,
            observed_at=datetime(2025, 4, 17, 12, tzinfo=timezone.utc),
            source_run_id=None,
        )
        assert n == 0
        assert called == []

    def test_filters_rows_missing_from_technology(self, monkeypatch):
        captured: list = []
        monkeypatch.setattr(
            "compute_mention_signals.execute_values",
            lambda cur, sql, rows, *a, **k: captured.append(list(rows)),
        )
        conn, _ = _mock_conn(["tech-a"])  # tech-ghost is NOT live
        gh_result = pl.DataFrame(
            {
                "entity_id": ["tech-a", "tech-ghost"],
                "week": [datetime(2025, 4, 14), datetime(2025, 4, 14)],
                "count": [5, 99],
            }
        )
        n = upsert_snapshot_signals(
            conn,
            gh_result,
            observed_at=datetime(2025, 4, 17, 12, tzinfo=timezone.utc),
            source_run_id=None,
        )
        assert n == 1
        assert [r[0] for r in captured[0]] == ["tech-a"]

    def test_none_source_run_id_preserved(self, monkeypatch):
        captured: list = []
        monkeypatch.setattr(
            "compute_mention_signals.execute_values",
            lambda cur, sql, rows, *a, **k: captured.append(list(rows)),
        )
        conn, _ = _mock_conn(["tech-a"])
        gh_result = pl.DataFrame(
            {
                "entity_id": ["tech-a"],
                "week": [datetime(2025, 4, 14)],
                "count": [5],
            }
        )
        upsert_snapshot_signals(
            conn,
            gh_result,
            observed_at=datetime(2025, 4, 17, 12, tzinfo=timezone.utc),
            source_run_id=None,
        )
        # source_run_id is column index 5
        assert captured[0][0][5] is None


class TestParseGhArchiveObservedAt:
    def test_parses_full_url(self):
        url = "https://data.gharchive.org/2025-04-17-12.json.gz"
        ts = _parse_gh_archive_observed_at(url)
        assert ts == datetime(2025, 4, 17, 12, 0, tzinfo=timezone.utc)

    def test_parses_filename_only(self):
        ts = _parse_gh_archive_observed_at("2025-04-17-12.json.gz")
        assert ts == datetime(2025, 4, 17, 12, 0, tzinfo=timezone.utc)

    def test_parses_midnight(self):
        ts = _parse_gh_archive_observed_at(
            "https://data.gharchive.org/2024-01-01-00.json.gz"
        )
        assert ts == datetime(2024, 1, 1, 0, 0, tzinfo=timezone.utc)

    def test_mis_formatted_url_falls_back_to_now(self, capsys):
        before = datetime.now(timezone.utc)
        ts = _parse_gh_archive_observed_at("https://example.com/garbage.json")
        after = datetime.now(timezone.utc)
        assert before <= ts <= after
        assert ts.tzinfo is timezone.utc
        captured = capsys.readouterr()
        assert "WARNING" in captured.err

    def test_none_url_falls_back_to_now(self, capsys):
        before = datetime.now(timezone.utc)
        ts = _parse_gh_archive_observed_at(None)
        after = datetime.now(timezone.utc)
        assert before <= ts <= after
        captured = capsys.readouterr()
        assert "WARNING" in captured.err

    def test_empty_url_falls_back_to_now(self, capsys):
        ts = _parse_gh_archive_observed_at("")
        assert ts.tzinfo is timezone.utc
        captured = capsys.readouterr()
        assert "WARNING" in captured.err

    def test_invalid_hour_in_url_falls_back(self, capsys):
        """25:00 is not a valid hour; regex matches but strptime fails → fallback."""
        ts = _parse_gh_archive_observed_at(
            "https://data.gharchive.org/2025-04-17-25.json.gz"
        )
        # 25 doesn't match \d{2} constraint being a valid hour; strptime rejects.
        # Note: the regex r'(\d{4}-\d{2}-\d{2})-(\d{2})\.json\.gz' matches; the
        # strptime %H 00..23 guard is what rejects this.
        captured = capsys.readouterr()
        assert "WARNING" in captured.err
        assert ts.tzinfo is timezone.utc
