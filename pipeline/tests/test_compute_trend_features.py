"""
Unit tests for compute_trend_features.py.

No database required — tests drive the pure computation functions directly.
"""

from __future__ import annotations

import sys
from pathlib import Path

import polars as pl
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from compute_trend_features import (
    _safe_slope,
    _safe_zscore_last,
    compute_from_metrics,
    compute_from_quality,
    merge_scores,
)


class TestSafeSlope:
    def test_positive_trend(self):
        xs = [0.0, 1.0, 2.0, 3.0]
        ys = [1.0, 2.0, 3.0, 4.0]
        assert _safe_slope(xs, ys) == pytest.approx(1.0)

    def test_flat_returns_zero(self):
        assert _safe_slope([0.0, 1.0, 2.0], [5.0, 5.0, 5.0]) == pytest.approx(0.0)

    def test_single_point_returns_zero(self):
        assert _safe_slope([0.0], [1.0]) == pytest.approx(0.0)

    def test_negative_trend(self):
        xs = [0.0, 1.0, 2.0]
        ys = [3.0, 2.0, 1.0]
        assert _safe_slope(xs, ys) < 0.0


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
        # Many high values followed by a tiny spike down → z far below -3 → clamped.
        values = [100.0] * 30 + [0.001]
        assert _safe_zscore_last(values) == pytest.approx(-3.0)

    def test_clamped_to_plus_three(self):
        # Many near-zero values followed by a massive spike → z far above +3 → clamped.
        values = [0.001] * 30 + [1000.0]
        assert _safe_zscore_last(values) == pytest.approx(3.0)


class TestComputeFromQuality:
    def test_all_scores_between_zero_and_one(self):
        quality = {"tech-a": 0.8, "tech-b": 0.3, "tech-c": 0.0, "tech-d": 1.0}
        result = compute_from_quality(quality)
        for scores in result.values():
            for v in scores.values():
                assert 0.0 <= v <= 1.0

    def test_low_quality_has_zero_breakout(self):
        result = compute_from_quality({"low": 0.2})
        assert result["low"]["breakout_score"] == pytest.approx(0.0)

    def test_high_quality_has_nonzero_breakout(self):
        result = compute_from_quality({"high": 0.9})
        assert result["high"]["breakout_score"] > 0.0


class TestComputeFromMetrics:
    def _make_df(self, rows: list[dict]) -> pl.DataFrame:
        from datetime import datetime, timedelta, timezone

        now = datetime.now(timezone.utc)
        records = []
        for i, r in enumerate(rows):
            records.append(
                {
                    "tech_id": r["tech_id"],
                    "metric_type": r.get("metric_type", "stars"),
                    "value": float(r["value"]),
                    "timestamp": now - timedelta(days=len(rows) - i),
                }
            )
        return pl.DataFrame(records)

    def test_growing_series_has_high_momentum(self):
        rows = [{"tech_id": "t", "value": v} for v in range(1, 11)]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert result["t"]["momentum_score"] > 0.5

    def test_declining_series_has_low_momentum(self):
        rows = [{"tech_id": "t", "value": v} for v in range(10, 0, -1)]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert result["t"]["momentum_score"] < 0.5

    def test_spike_at_end_triggers_high_breakout(self):
        rows = [{"tech_id": "t", "value": 1.0}] * 9 + [{"tech_id": "t", "value": 100.0}]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert result["t"]["breakout_score"] > 0.5

    def test_flat_series_has_zero_breakout(self):
        rows = [{"tech_id": "t", "value": 5.0}] * 10
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        assert result["t"]["breakout_score"] == pytest.approx(0.0)

    def test_all_scores_bounded(self):
        rows = [{"tech_id": "t", "value": v * 10} for v in range(1, 20)]
        df = self._make_df(rows)
        result = compute_from_metrics(df)
        for v in result["t"].values():
            assert 0.0 <= v <= 1.0


class TestMergeScores:
    def test_metric_scores_preferred_over_fallback(self):
        metric_scores = {"t": {"growth_score": 0.9, "momentum_score": 0.8, "breakout_score": 0.7}}
        quality = {"t": 0.1}  # low quality → fallback would be low
        df = merge_scores(metric_scores, quality)
        row = df.filter(pl.col("tech_id") == "t").to_dicts()[0]
        assert row["growth_score"] == pytest.approx(0.9)

    def test_missing_metric_falls_back_to_quality(self):
        quality = {"no-metric": 0.8}
        df = merge_scores({}, quality)
        row = df.filter(pl.col("tech_id") == "no-metric").to_dicts()[0]
        assert row["growth_score"] > 0.0

    def test_output_covers_all_ids(self):
        quality = {"a": 0.5, "b": 0.3, "c": 0.9}
        metric_scores = {"a": {"growth_score": 0.7, "momentum_score": 0.6, "breakout_score": 0.0}}
        df = merge_scores(metric_scores, quality)
        assert set(df["tech_id"].to_list()) == {"a", "b", "c"}

    def test_all_output_scores_bounded(self):
        quality = {"x": 0.5}
        df = merge_scores({}, quality)
        for col in ["growth_score", "momentum_score", "breakout_score"]:
            val = df[col][0]
            assert 0.0 <= val <= 1.0
