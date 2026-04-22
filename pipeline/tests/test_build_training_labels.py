"""Tests for build_training_labels.py."""

import math
from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock

import numpy as np
import pytest

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from _trend_window import find_effective_data_max
from build_training_labels import (
    build_labeled_dataset,
    normalize_labels,
)


class TestNormalizeLabels:
    def test_empty(self):
        assert normalize_labels({}) == {}

    def test_single_value(self):
        result = normalize_labels({"a": 100.0})
        assert result["a"] == pytest.approx(1.0)

    def test_zero_value(self):
        result = normalize_labels({"a": 0.0, "b": 100.0})
        assert result["a"] == 0.0
        assert result["b"] == pytest.approx(1.0)

    def test_monotonic(self):
        result = normalize_labels({"a": 1.0, "b": 10.0, "c": 100.0})
        assert result["a"] < result["b"] < result["c"]
        assert result["c"] == pytest.approx(1.0)

    def test_log_compression(self):
        """Large values should be compressed — 1000x diff should NOT produce 1000x label diff."""
        result = normalize_labels({"small": 1.0, "big": 1000.0})
        ratio = result["big"] / result["small"] if result["small"] > 0 else float("inf")
        assert ratio < 10  # log compression working


class TestBuildLabeledDataset:
    def _make_features(self, n_entities: int, feature_order: list[str]) -> dict:
        features = {}
        for i in range(n_entities):
            eid = f"entity-{i}"
            features[eid] = {}
            for fname in feature_order:
                features[eid][fname] = {
                    "value": float(i + 1) / n_entities,
                    "confidence": 0.8,
                }
        return features

    def test_basic_shape(self):
        feature_order = ["growth_7d", "momentum_7d"]
        features = self._make_features(5, feature_order)
        labels = {"entity-0": 0.1, "entity-2": 0.5, "entity-4": 1.0}

        X, y, eids, cols = build_labeled_dataset(features, labels, feature_order)

        assert X.shape[1] == 4  # 2 features + 2 confidences
        assert len(y) == len(eids)
        assert len(cols) == 4
        assert cols == ["growth_7d", "momentum_7d", "growth_7d_conf", "momentum_7d_conf"]

    def test_unlabeled_entities_get_zero(self):
        feature_order = ["growth_7d"]
        features = self._make_features(3, feature_order)
        labels = {"entity-1": 0.7}  # Only one entity has a label

        X, y, eids, _ = build_labeled_dataset(features, labels, feature_order)

        # All 3 entities should be present
        assert len(eids) == 3
        label_map = dict(zip(eids, y))
        assert label_map["entity-1"] == pytest.approx(0.7)
        assert label_map["entity-0"] == pytest.approx(0.0)
        assert label_map["entity-2"] == pytest.approx(0.0)

    def test_zero_feature_rows_filtered(self):
        feature_order = ["growth_7d"]
        features = {
            "has-data": {"growth_7d": {"value": 0.5, "confidence": 0.8}},
            "no-data": {"growth_7d": {"value": 0.0, "confidence": 0.0}},
        }
        labels = {"has-data": 0.5, "no-data": 0.1}

        X, y, eids, _ = build_labeled_dataset(features, labels, feature_order)

        assert "has-data" in eids
        assert "no-data" not in eids

    def test_feature_order_respected(self):
        feature_order = ["feat_a", "feat_b", "feat_c"]
        features = {
            "e1": {
                "feat_a": {"value": 0.1, "confidence": 0.9},
                "feat_b": {"value": 0.2, "confidence": 0.8},
                "feat_c": {"value": 0.3, "confidence": 0.7},
            }
        }
        labels = {"e1": 0.5}

        X, y, eids, cols = build_labeled_dataset(features, labels, feature_order)

        assert X[0, 0] == pytest.approx(0.1)  # feat_a value
        assert X[0, 1] == pytest.approx(0.2)  # feat_b value
        assert X[0, 2] == pytest.approx(0.3)  # feat_c value
        assert X[0, 3] == pytest.approx(0.9)  # feat_a conf
        assert X[0, 4] == pytest.approx(0.8)  # feat_b conf
        assert X[0, 5] == pytest.approx(0.7)  # feat_c conf

    def test_missing_features_zero_filled(self):
        feature_order = ["feat_a", "feat_b"]
        features = {
            "e1": {"feat_a": {"value": 0.5, "confidence": 0.8}},
            # feat_b is missing
        }
        labels = {"e1": 0.3}

        X, y, eids, _ = build_labeled_dataset(features, labels, feature_order)

        assert X[0, 0] == pytest.approx(0.5)  # feat_a value
        assert X[0, 1] == pytest.approx(0.0)  # feat_b value (missing)
        assert X[0, 2] == pytest.approx(0.8)  # feat_a conf
        assert X[0, 3] == pytest.approx(0.0)  # feat_b conf (missing)


class TestFindEffectiveDataMax:
    def _fake_conn(self, result):
        conn = MagicMock()
        cur = conn.cursor.return_value.__enter__.return_value
        cur.fetchone.return_value = (result,) if result is not None else (None,)
        return conn

    def test_picks_naive_max_when_dense_tail(self):
        tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(tail)
        assert find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100) == tail

    def test_returns_none_when_no_bucket_qualifies(self):
        conn = self._fake_conn(None)
        assert find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100) is None

    def test_adds_timezone_when_naive(self):
        naive = datetime(2023, 6, 5)  # no tzinfo
        conn = self._fake_conn(naive)
        eff = find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100)
        assert eff is not None
        assert eff.tzinfo is timezone.utc

    def test_sql_parametrization(self):
        # Guard that the SQL uses both numeric parameters (not string interpolation),
        # so mis-typed args raise rather than silently producing wrong results.
        tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(tail)
        find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100)
        cur = conn.cursor.return_value.__enter__.return_value
        args, kwargs = cur.execute.call_args
        # execute(sql, params) — params is the second positional arg
        assert args[1] == (14, 100)
