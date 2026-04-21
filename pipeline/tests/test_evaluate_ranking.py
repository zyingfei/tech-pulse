"""
Unit tests for evaluate_ranking.py.

No database required — tests drive pure computation functions directly.
"""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from evaluate_ranking import compute_metrics, load_canonical_names, score_entity


class TestScoreEntity:
    def test_basic_scoring(self):
        features = {
            "growth_30d": {"value": 0.8, "confidence": 1.0},
            "momentum_30d": {"value": 0.6, "confidence": 0.5},
        }
        weights = {"growth_30d": 0.5, "momentum_30d": 0.5}
        # 0.8 * 0.5 * 1.0 + 0.6 * 0.5 * 0.5 = 0.4 + 0.15 = 0.55
        assert score_entity(features, weights) == pytest.approx(0.55)

    def test_confidence_gating(self):
        """Zero confidence → zero contribution regardless of value."""
        features = {
            "growth_30d": {"value": 1.0, "confidence": 0.0},
        }
        weights = {"growth_30d": 1.0}
        assert score_entity(features, weights) == pytest.approx(0.0)

    def test_missing_feature_ignored(self):
        features = {"growth_30d": {"value": 0.5, "confidence": 1.0}}
        weights = {"growth_30d": 0.5, "pagerank": 0.5}
        # pagerank missing → only growth_30d contributes
        assert score_entity(features, weights) == pytest.approx(0.25)

    def test_empty_weights(self):
        features = {"growth_30d": {"value": 0.8, "confidence": 1.0}}
        assert score_entity(features, {}) == pytest.approx(0.0)

    def test_empty_features(self):
        weights = {"growth_30d": 0.5}
        assert score_entity({}, weights) == pytest.approx(0.0)


class TestComputeMetrics:
    def _make_features(self, n: int, score_base: float = 0.5) -> dict:
        """Generate n entities with varying features."""
        features = {}
        for i in range(n):
            tech_id = f"tech-{i:03d}"
            features[tech_id] = {
                "growth_30d": {"value": score_base + i * 0.01, "confidence": 0.8},
                "momentum_30d": {"value": 0.3 + i * 0.02, "confidence": 0.6},
                "breakout_7d": {"value": 0.1, "confidence": 0.9},
                "pagerank": {"value": 0.2 + i * 0.01, "confidence": 1.0},
            }
        return features

    def _make_categories(self, n: int, cat_count: int = 3) -> dict:
        cats = ["ai", "databases", "devops"]
        return {f"tech-{i:03d}": cats[i % cat_count] for i in range(n)}

    def test_empty_features(self):
        weights = {"growth_30d": 0.5}
        metrics, top_k = compute_metrics({}, weights, {})
        assert metrics["entity_count"] == 0
        assert metrics["coverage"] == 0.0
        assert metrics["zero_score_rate"] == 1.0
        assert top_k == []

    def test_basic_metrics(self):
        features = self._make_features(20)
        categories = self._make_categories(20)
        weights = {"growth_30d": 0.4, "momentum_30d": 0.3, "breakout_7d": 0.2, "pagerank": 0.1}
        metrics, top_k = compute_metrics(features, weights, categories)

        assert metrics["entity_count"] == 20
        assert 0.0 <= metrics["coverage"] <= 1.0
        assert 0.0 <= metrics["zero_score_rate"] <= 1.0
        assert 0.0 <= metrics["confidence_coverage"] <= 1.0
        assert metrics["category_diversity"] > 0.0  # 3 categories → nonzero entropy
        assert metrics["category_count"] > 0
        assert len(top_k) == 10

    def test_coverage_requires_three_nonzero(self):
        """Only entities with ≥ 3 non-zero features count toward coverage."""
        features = {
            "a": {
                "f1": {"value": 1.0, "confidence": 1.0},
                "f2": {"value": 1.0, "confidence": 1.0},
                "f3": {"value": 1.0, "confidence": 1.0},
            },
            "b": {
                "f1": {"value": 1.0, "confidence": 1.0},
                "f2": {"value": 0.0, "confidence": 1.0},
                "f3": {"value": 0.0, "confidence": 1.0},
            },
        }
        weights = {"f1": 0.5, "f2": 0.3, "f3": 0.2}
        metrics, _ = compute_metrics(features, weights, {})
        assert metrics["coverage"] == pytest.approx(0.5)  # 1 of 2

    def test_confidence_coverage(self):
        """Confidence coverage: fraction of top-10 features with confidence > 0.5."""
        features = {
            "a": {
                "f1": {"value": 1.0, "confidence": 0.8},  # > 0.5 ✓
                "f2": {"value": 1.0, "confidence": 0.2},  # ≤ 0.5 ✗
            },
        }
        weights = {"f1": 0.5, "f2": 0.5}
        metrics, _ = compute_metrics(features, weights, {})
        assert metrics["confidence_coverage"] == pytest.approx(0.5)  # 1 of 2

    def test_top_k_stability_with_baseline(self):
        features = self._make_features(20)
        categories = self._make_categories(20)
        weights = {"growth_30d": 0.5, "momentum_30d": 0.5}

        _, top_k = compute_metrics(features, weights, categories)
        top_k_ids = [item["tech_id"] for item in top_k]

        # Same baseline → Jaccard = 1.0
        metrics_same, _ = compute_metrics(features, weights, categories, baseline_top_k=top_k_ids)
        assert metrics_same["top_k_stability"] == pytest.approx(1.0)

    def test_top_k_stability_disjoint(self):
        features = self._make_features(20)
        categories = self._make_categories(20)
        weights = {"growth_30d": 0.5}

        # Baseline with completely different IDs
        disjoint_baseline = [f"other-{i}" for i in range(10)]
        metrics, _ = compute_metrics(features, weights, categories, baseline_top_k=disjoint_baseline)
        assert metrics["top_k_stability"] == pytest.approx(0.0)

    def test_score_distribution(self):
        features = self._make_features(20, score_base=0.1)
        weights = {"growth_30d": 1.0}
        metrics, _ = compute_metrics(features, weights, {})
        dist = metrics["score_distribution"]
        assert dist["p25"] <= dist["p50"] <= dist["p75"] <= dist["max"]
        assert dist["max"] > 0

    def test_top_k_sorted_descending(self):
        features = self._make_features(20)
        weights = {"growth_30d": 0.5, "momentum_30d": 0.3}
        _, top_k = compute_metrics(features, weights, {})
        scores = [item["score"] for item in top_k]
        assert scores == sorted(scores, reverse=True)

    def test_category_diversity_single_cat(self):
        """Single category → entropy = 0."""
        features = self._make_features(5)
        categories = {f"tech-{i:03d}": "ai" for i in range(5)}
        weights = {"growth_30d": 1.0}
        metrics, _ = compute_metrics(features, weights, categories)
        assert metrics["category_diversity"] == pytest.approx(0.0)

    def test_duplicate_rate_with_canonical_names(self):
        """Duplicate canonical names should be detected."""
        features = {
            "a": {"f1": {"value": 1.0, "confidence": 1.0}},
            "b": {"f1": {"value": 0.9, "confidence": 1.0}},
            "c": {"f1": {"value": 0.8, "confidence": 1.0}},
        }
        weights = {"f1": 1.0}
        # a and b share the same canonical name
        canonical_names = {"a": "react", "b": "react", "c": "vue"}
        metrics, _ = compute_metrics(features, weights, {}, canonical_names=canonical_names)
        # 1 duplicate out of 3 in top-K
        assert metrics["duplicate_rate"] == pytest.approx(1 / 3, abs=0.01)

    def test_duplicate_rate_zero_when_unique(self):
        features = self._make_features(5)
        canonical_names = {f"tech-{i:03d}": f"name-{i}" for i in range(5)}
        weights = {"growth_30d": 1.0}
        metrics, _ = compute_metrics(features, weights, {}, canonical_names=canonical_names)
        assert metrics["duplicate_rate"] == pytest.approx(0.0)


class TestLoadCanonicalNames:
    def test_uses_name_column_not_canonical_name(self):
        """load_canonical_names must query 'name', not the non-existent 'canonical_name' column."""
        from unittest.mock import MagicMock

        row_a = ("tech-a", "python")
        row_b = ("tech-b", "rust")
        cursor = MagicMock()
        cursor.fetchall.return_value = [row_a, row_b]
        conn = MagicMock()
        conn.cursor.return_value.__enter__ = lambda s: cursor
        conn.cursor.return_value.__exit__ = MagicMock(return_value=False)

        result = load_canonical_names(conn)

        sql_called = cursor.execute.call_args[0][0]
        assert "canonical_name" not in sql_called, (
            f"Query must not reference 'canonical_name' (column does not exist): {sql_called}"
        )
        assert "name" in sql_called
        assert result == {"tech-a": "python", "tech-b": "rust"}
