"""Unit tests for train_ranker.py — LinearScorer distillation trainer."""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from train_ranker import build_feature_matrix, write_feature_schema


class TestBuildFeatureMatrix:
    def test_basic_matrix_shape(self):
        features = {
            "tech-a": {
                "growth_7d": {"value": 0.8, "confidence": 0.9},
                "pagerank": {"value": 0.5, "confidence": 1.0},
            },
            "tech-b": {
                "growth_7d": {"value": 0.3, "confidence": 0.7},
            },
        }
        feature_order = ["growth_7d", "pagerank"]
        X, entity_ids, col_names = build_feature_matrix(features, feature_order)

        assert X.shape == (2, 4)  # 2 entities, 2 features * 2 (value + confidence)
        assert entity_ids == ["tech-a", "tech-b"]
        assert col_names == ["growth_7d", "pagerank", "growth_7d_conf", "pagerank_conf"]

    def test_values_in_correct_positions(self):
        features = {
            "tech-a": {
                "f1": {"value": 0.5, "confidence": 0.8},
                "f2": {"value": 0.3, "confidence": 0.6},
            },
        }
        feature_order = ["f1", "f2"]
        X, _, _ = build_feature_matrix(features, feature_order)

        assert X[0, 0] == pytest.approx(0.5)  # f1 value
        assert X[0, 1] == pytest.approx(0.3)  # f2 value
        assert X[0, 2] == pytest.approx(0.8)  # f1 confidence
        assert X[0, 3] == pytest.approx(0.6)  # f2 confidence

    def test_missing_feature_is_zero(self):
        features = {
            "tech-a": {
                "f1": {"value": 0.5, "confidence": 0.8},
            },
        }
        feature_order = ["f1", "f2"]
        X, _, _ = build_feature_matrix(features, feature_order)

        assert X[0, 0] == pytest.approx(0.5)  # f1 value present
        assert X[0, 1] == pytest.approx(0.0)  # f2 value missing → 0
        assert X[0, 2] == pytest.approx(0.8)  # f1 confidence present
        assert X[0, 3] == pytest.approx(0.0)  # f2 confidence missing → 0

    def test_empty_features(self):
        X, entity_ids, _ = build_feature_matrix({}, ["f1"])
        assert X.shape == (0, 2)
        assert entity_ids == []

    def test_entity_ids_sorted(self):
        features = {
            "z": {"f1": {"value": 0.1, "confidence": 1.0}},
            "a": {"f1": {"value": 0.9, "confidence": 1.0}},
            "m": {"f1": {"value": 0.5, "confidence": 1.0}},
        }
        _, entity_ids, _ = build_feature_matrix(features, ["f1"])
        assert entity_ids == ["a", "m", "z"]


class TestWriteFeatureSchema:
    def test_schema_content(self, tmp_path):
        output = tmp_path / "test.schema.json"
        schema = write_feature_schema(
            feature_order=["growth_7d", "pagerank"],
            feature_set_version="v2",
            onnx_input_name="input",
            onnx_output_name="variable",
            output_path=output,
        )

        assert output.exists()
        with open(output) as f:
            loaded = json.load(f)

        assert loaded["feature_set_version"] == "v2"
        assert loaded["feature_columns"] == ["growth_7d", "pagerank"]
        assert loaded["confidence_columns"] == ["growth_7d_conf", "pagerank_conf"]
        assert loaded["input_layout"] == "values_then_confidences"
        assert loaded["onnx_input_name"] == "input"
        assert loaded["onnx_output_name"] == "variable"
        assert "feature_schema_hash" in loaded
        assert len(loaded["feature_schema_hash"]) == 16

    def test_schema_hash_deterministic(self, tmp_path):
        schema1 = write_feature_schema(["a", "b"], "v2", "in", "out", tmp_path / "s1.json")
        schema2 = write_feature_schema(["a", "b"], "v2", "in", "out", tmp_path / "s2.json")
        assert schema1["feature_schema_hash"] == schema2["feature_schema_hash"]

    def test_schema_hash_changes_with_order(self, tmp_path):
        schema1 = write_feature_schema(["a", "b"], "v2", "in", "out", tmp_path / "s1.json")
        schema2 = write_feature_schema(["b", "a"], "v2", "in", "out", tmp_path / "s2.json")
        assert schema1["feature_schema_hash"] != schema2["feature_schema_hash"]
