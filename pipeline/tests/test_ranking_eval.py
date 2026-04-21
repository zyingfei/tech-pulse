"""Unit tests for ranking_eval.py — shared evaluation primitives."""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from ranking_eval import (
    compute_ndcg,
    compute_recall_at_k,
    compute_spearman,
    compute_top_k_jaccard,
    score_linear,
)


class TestScoreLinear:
    def test_basic(self):
        features = {
            "growth_30d": {"value": 0.8, "confidence": 1.0},
            "momentum_30d": {"value": 0.6, "confidence": 0.5},
        }
        weights = {"growth_30d": 0.5, "momentum_30d": 0.5}
        assert score_linear(features, weights) == pytest.approx(0.55)

    def test_missing_feature(self):
        features = {"growth_30d": {"value": 0.5, "confidence": 1.0}}
        weights = {"growth_30d": 0.5, "pagerank": 0.5}
        assert score_linear(features, weights) == pytest.approx(0.25)

    def test_empty(self):
        assert score_linear({}, {"a": 1.0}) == pytest.approx(0.0)
        assert score_linear({"a": {"value": 1.0, "confidence": 1.0}}, {}) == pytest.approx(0.0)


class TestComputeNdcg:
    def test_perfect_ranking(self):
        predicted = [1.0, 0.8, 0.6, 0.4, 0.2]
        true = [1.0, 0.8, 0.6, 0.4, 0.2]
        assert compute_ndcg(predicted, true, 5) == pytest.approx(1.0)

    def test_reversed_ranking(self):
        predicted = [0.2, 0.4, 0.6, 0.8, 1.0]
        true = [1.0, 0.8, 0.6, 0.4, 0.2]
        ndcg = compute_ndcg(predicted, true, 5)
        assert 0.0 < ndcg < 1.0

    def test_empty(self):
        assert compute_ndcg([], [], 5) == 0.0

    def test_k_larger_than_list(self):
        predicted = [1.0, 0.5]
        true = [1.0, 0.5]
        assert compute_ndcg(predicted, true, 10) == pytest.approx(1.0)


class TestComputeRecallAtK:
    def test_perfect_overlap(self):
        assert compute_recall_at_k(["a", "b", "c"], ["a", "b", "c"], 3) == pytest.approx(1.0)

    def test_no_overlap(self):
        assert compute_recall_at_k(["a", "b", "c"], ["d", "e", "f"], 3) == pytest.approx(0.0)

    def test_partial_overlap(self):
        assert compute_recall_at_k(["a", "b", "c"], ["a", "d", "e"], 3) == pytest.approx(1 / 3)

    def test_empty(self):
        assert compute_recall_at_k([], ["a"], 3) == pytest.approx(0.0)


class TestComputeTopKJaccard:
    def test_identical(self):
        assert compute_top_k_jaccard(["a", "b"], ["a", "b"], 2) == pytest.approx(1.0)

    def test_disjoint(self):
        assert compute_top_k_jaccard(["a", "b"], ["c", "d"], 2) == pytest.approx(0.0)

    def test_half_overlap(self):
        assert compute_top_k_jaccard(["a", "b"], ["a", "c"], 2) == pytest.approx(1 / 3)


class TestComputeSpearman:
    def test_perfect_correlation(self):
        assert compute_spearman([1.0, 2.0, 3.0], [1.0, 2.0, 3.0]) == pytest.approx(1.0)

    def test_perfect_negative(self):
        assert compute_spearman([1.0, 2.0, 3.0], [3.0, 2.0, 1.0]) == pytest.approx(-1.0)

    def test_single_element(self):
        assert compute_spearman([1.0], [1.0]) == 0.0
