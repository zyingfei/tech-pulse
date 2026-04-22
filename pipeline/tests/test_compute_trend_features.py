"""
Unit tests for compute_trend_features.py.

No database required — tests drive the pure computation functions directly.
"""

from __future__ import annotations

import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import MagicMock

import polars as pl
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from compute_trend_features import (
    _safe_zscore_last,
    compute_from_metrics,
    compute_from_quality,
    compute_window_features,
    load_trend_metrics,
    merge_features,
)


class TestSafeZscoreLast:
    def test_last_value_above_mean_gives_positive(self):
        values = [1.0, 1.0, 1.0, 5.0]
        z = _safe_zscore_last(values)
        assert z > 0.0

    def test_constant_series_returns_zero(self):
        assert _safe_zscore_last([3.0, 3.0, 3.0]) == pytest.approx(0.0)

    def test_single_value_returns_zero(self):
        assert _safe_zscore_last([42.0]) == pytest.approx(0.0)

    def test_clamped_to_minus_three(self):
        values = [100.0] * 30 + [0.001]
        assert _safe_zscore_last(values) == pytest.approx(-3.0)

    def test_clamped_to_plus_three(self):
        values = [0.001] * 30 + [1000.0]
        assert _safe_zscore_last(values) == pytest.approx(3.0)


class TestComputeWindowFeatures:
    def _make_df(self, values: list[float], days_back: int = 30) -> pl.DataFrame:
        """Create a single-source time series DataFrame."""
        now = datetime.now(timezone.utc)
        n = len(values)
        return pl.DataFrame({
            "tech_id": ["t"] * n,
            "metric_type": ["hn_mentions"] * n,
            "value": [float(v) for v in values],
            "timestamp": [now - timedelta(days=days_back - i) for i in range(n)],
        })

    def test_growing_series_has_high_momentum(self):
        df = self._make_df(list(range(1, 15)))
        anchor = datetime.now(timezone.utc)
        feats = compute_window_features(df, 30, anchor)
        assert feats["momentum"] > 0.5

    def test_declining_series_has_low_momentum(self):
        df = self._make_df(list(range(14, 0, -1)))
        anchor = datetime.now(timezone.utc)
        feats = compute_window_features(df, 30, anchor)
        assert feats["momentum"] < 0.5

    def test_spike_triggers_breakout(self):
        values = [1.0] * 12 + [100.0]
        df = self._make_df(values)
        anchor = datetime.now(timezone.utc)
        feats = compute_window_features(df, 30, anchor)
        assert feats["breakout"] > 0.1

    def test_flat_series_no_breakout(self):
        df = self._make_df([5.0] * 14)
        anchor = datetime.now(timezone.utc)
        feats = compute_window_features(df, 30, anchor)
        assert feats["breakout"] == pytest.approx(0.0)

    def test_all_scores_bounded(self):
        df = self._make_df([v * 10 for v in range(1, 20)])
        anchor = datetime.now(timezone.utc)
        feats = compute_window_features(df, 90, anchor)
        for v in feats.values():
            assert 0.0 <= v <= 1.0


class TestComputeFromMetrics:
    def _make_df(self, rows: list[dict]) -> pl.DataFrame:
        now = datetime.now(timezone.utc)
        records = []
        for i, r in enumerate(rows):
            records.append({
                "tech_id": r["tech_id"],
                "metric_type": r.get("metric_type", "hn_mentions"),
                "value": float(r["value"]),
                "timestamp": now - timedelta(days=len(rows) - i),
            })
        return pl.DataFrame(records)

    def test_returns_multi_window_features(self):
        rows = [{"tech_id": "t", "value": v} for v in range(1, 20)]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert "t" in result
        # Should have composite source with all windows
        assert "composite" in result["t"]
        composite = result["t"]["composite"]
        for window in [7, 30, 90]:
            assert f"growth_{window}d" in composite
            assert f"momentum_{window}d" in composite
            assert f"breakout_{window}d" in composite
            assert f"confidence_{window}d" in composite

    def test_per_source_features(self):
        rows = [
            {"tech_id": "t", "metric_type": "hn_mentions", "value": v}
            for v in range(1, 10)
        ]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert "hn_mentions" in result["t"]

    def test_growing_series_positive_growth(self):
        rows = [{"tech_id": "t", "value": v * 10} for v in range(1, 20)]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert result["t"]["composite"]["growth_90d"] > 0.0

    def test_all_scores_bounded(self):
        rows = [{"tech_id": "t", "value": v * 10} for v in range(1, 20)]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        for source_feats in result["t"].values():
            for v in source_feats.values():
                assert 0.0 <= v <= 1.0


class TestComputeFromQuality:
    def test_all_windows_present(self):
        result = compute_from_quality({"t": 0.8})
        composite = result["t"]["composite"]
        for window in [7, 30, 90]:
            assert f"growth_{window}d" in composite
            assert f"momentum_{window}d" in composite
            assert f"breakout_{window}d" in composite
            assert f"confidence_{window}d" in composite

    def test_confidence_is_zero(self):
        """Quality fallback entities have no evidence → confidence=0."""
        result = compute_from_quality({"t": 0.9})
        composite = result["t"]["composite"]
        for window in [7, 30, 90]:
            assert composite[f"confidence_{window}d"] == 0.0

    def test_values_heavily_discounted(self):
        """Fallback values should be ×0.1 discounted."""
        result = compute_from_quality({"t": 1.0})
        composite = result["t"]["composite"]
        # growth at qs=1.0 would be 0.8, discounted = 0.08
        assert composite["growth_90d"] == pytest.approx(0.08)

    def test_all_scores_bounded(self):
        result = compute_from_quality({"t": 0.5, "u": 1.0, "v": 0.0})
        for tech_feats in result.values():
            for source_feats in tech_feats.values():
                for val in source_feats.values():
                    assert 0.0 <= val <= 1.0


class TestMergeFeatures:
    def test_metric_features_preferred(self):
        """Entities with metric data use computed features, not fallback."""
        metric = {"t": {"composite": {"growth_90d": 0.9, "momentum_90d": 0.8}}}
        quality = {"t": 0.1}
        result = merge_features(metric, quality)
        assert result["t"]["composite"]["growth_90d"] == 0.9

    def test_missing_metric_falls_back(self):
        quality = {"no-metric": 0.8}
        result = merge_features({}, quality)
        assert "no-metric" in result
        assert result["no-metric"]["composite"]["growth_90d"] > 0.0

    def test_all_tech_ids_covered(self):
        quality = {"a": 0.5, "b": 0.3, "c": 0.9}
        metric = {"a": {"composite": {"growth_90d": 0.7}}}
        result = merge_features(metric, quality)
        assert set(result.keys()) == {"a", "b", "c"}

    def test_no_confidence_baking(self):
        """Values must NOT be multiplied by confidence in merge."""
        metric = {
            "t": {
                "composite": {
                    "growth_90d": 0.8,
                    "confidence_90d": 0.3,
                }
            }
        }
        quality = {"t": 0.5}
        result = merge_features(metric, quality)
        # Value should remain 0.8, not 0.8 * 0.3
        assert result["t"]["composite"]["growth_90d"] == 0.8


class TestLoadTrendMetricsAnchor:
    """Ensure load_trend_metrics uses outlier-resistant anchor, not naive MAX."""

    def _fake_conn(self, effective_max: datetime | None, select_rows: list):
        """Build a MagicMock connection that:
        1. Returns ``effective_max`` for the find_effective_data_max query.
        2. Returns ``select_rows`` for the subsequent SELECT … FROM trend_metric.

        Both queries share the same cursor context-manager pattern.
        """
        conn = MagicMock()
        cur = conn.cursor.return_value.__enter__.return_value
        # fetchone is called by find_effective_data_max; fetchall by load_trend_metrics' SELECT.
        cur.fetchone.return_value = (effective_max,) if effective_max is not None else (None,)
        cur.fetchall.return_value = select_rows
        return conn

    def test_isolated_future_outlier_does_not_anchor(self):
        """With only find_effective_data_max returning the real tail, load_trend_metrics
        must compute cutoff from that tail — not from a far-future outlier."""
        real_tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        # Simulate: DB contains outlier at 2025-04-17 but find_effective_data_max
        # (mocked here) correctly rejects it and returns the real tail.
        conn = self._fake_conn(effective_max=real_tail, select_rows=[])
        load_trend_metrics(conn, window_days=90)

        cur = conn.cursor.return_value.__enter__.return_value
        # The SELECT is the second execute() call (first was find_effective_data_max).
        call_args = cur.execute.call_args_list[-1]
        sql, params = call_args[0]
        cutoff = params[0]
        # Anchored on real_tail (2023-06-05), cutoff = real_tail - 90d = 2023-03-07.
        # If load_trend_metrics had naively used MAX, cutoff would be in 2025.
        assert cutoff.year == 2023
        assert cutoff < real_tail

    def test_empty_trend_metric_falls_back_to_now(self):
        """When find_effective_data_max returns None (empty/sparse table),
        load_trend_metrics anchors on now() and still emits a SELECT."""
        conn = self._fake_conn(effective_max=None, select_rows=[])
        now_before = datetime.now(timezone.utc)
        load_trend_metrics(conn, window_days=30)
        now_after = datetime.now(timezone.utc)

        cur = conn.cursor.return_value.__enter__.return_value
        call_args = cur.execute.call_args_list[-1]
        sql, params = call_args[0]
        cutoff = params[0]
        # Cutoff should be approximately (now - 30d).
        expected_min = now_before - timedelta(days=30, seconds=5)
        expected_max = now_after - timedelta(days=30) + timedelta(seconds=5)
        assert expected_min <= cutoff <= expected_max

    def test_select_uses_metric_type_allowlist(self):
        """Defense-in-depth: SELECT must filter to allowlisted metric_types only.

        Uses parametrized ANY(ARRAY) rather than hardcoded IN(...) so the
        list flows from _trend_window.DEFAULT_ANCHOR_METRIC_TYPES (hn_mentions
        today; depends_on lives in tech_adjacency, not trend_metric, so it
        is intentionally excluded).
        """
        real_tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(effective_max=real_tail, select_rows=[])
        load_trend_metrics(conn, window_days=30)

        cur = conn.cursor.return_value.__enter__.return_value
        call_args = cur.execute.call_args_list[-1]
        sql = call_args[0][0]
        params = call_args[0][1]
        assert "metric_type = ANY" in sql
        # Last positional param is the allowlist (list form for psycopg2
        # array binding).
        assert params[-1] == ["hn_mentions"]
