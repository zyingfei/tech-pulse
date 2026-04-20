"""
Unit tests for promote_feature_snapshot.py.

Tests the promotion gate logic without a real database — uses mocking.
"""

from __future__ import annotations

import sys
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from promote_feature_snapshot import check_thresholds, METRIC_THRESHOLDS


class TestCheckThresholds:
    def test_passing_metrics(self):
        metrics = {"coverage": 0.9, "confidence_coverage": 0.7}
        violations = check_thresholds(metrics)
        assert violations == []

    def test_failing_coverage(self):
        metrics = {"coverage": 0.3, "confidence_coverage": 0.7}
        violations = check_thresholds(metrics)
        assert len(violations) == 1
        assert "coverage" in violations[0]

    def test_failing_both(self):
        metrics = {"coverage": 0.1, "confidence_coverage": 0.1}
        violations = check_thresholds(metrics)
        assert len(violations) == 2

    def test_missing_metric_not_flagged(self):
        metrics = {}
        violations = check_thresholds(metrics)
        assert violations == []

    def test_exact_threshold_passes(self):
        metrics = {k: v for k, v in METRIC_THRESHOLDS.items()}
        violations = check_thresholds(metrics)
        assert violations == []
