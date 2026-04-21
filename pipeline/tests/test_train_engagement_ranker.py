"""Tests for train_engagement_ranker.py — dataset loading and schema writing."""

import json
import tempfile
from pathlib import Path

import numpy as np
import pytest

import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from train_engagement_ranker import load_dataset, write_feature_schema


class TestLoadDataset:
    def test_roundtrip(self, tmp_path):
        """Save and reload a dataset."""
        X = np.array([[0.1, 0.2], [0.3, 0.4]], dtype=np.float32)
        y = np.array([0.5, 0.6], dtype=np.float32)
        entity_ids = np.array(["e1", "e2"])
        column_names = np.array(["feat_a", "feat_a_conf"])

        path = tmp_path / "test.npz"
        np.savez_compressed(path, X=X, y=y, entity_ids=entity_ids, column_names=column_names)

        X2, y2, eids2, cols2 = load_dataset(path)

        np.testing.assert_array_almost_equal(X2, X)
        np.testing.assert_array_almost_equal(y2, y)
        assert eids2 == ["e1", "e2"]
        assert cols2 == ["feat_a", "feat_a_conf"]


class TestWriteFeatureSchema:
    def test_basic_schema(self, tmp_path):
        schema_path = tmp_path / "test.schema.json"
        feature_order = ["growth_7d", "momentum_7d"]

        schema = write_feature_schema(
            feature_order, "v2", "input", "variable", schema_path
        )

        assert schema["feature_set_version"] == "v2"
        assert schema["feature_columns"] == ["growth_7d", "momentum_7d"]
        assert schema["confidence_columns"] == ["growth_7d_conf", "momentum_7d_conf"]
        assert len(schema["all_input_columns"]) == 4
        assert schema["input_layout"] == "values_then_confidences"
        assert schema["model_type"] == "lightgbm"
        assert len(schema["feature_schema_hash"]) == 16

        # Verify file was written
        with open(schema_path) as f:
            loaded = json.load(f)
        assert loaded == schema

    def test_schema_hash_deterministic(self, tmp_path):
        feature_order = ["a", "b", "c"]
        s1 = write_feature_schema(feature_order, "v2", "in", "out", tmp_path / "s1.json")
        s2 = write_feature_schema(feature_order, "v2", "in", "out", tmp_path / "s2.json")
        assert s1["feature_schema_hash"] == s2["feature_schema_hash"]

    def test_different_order_different_hash(self, tmp_path):
        s1 = write_feature_schema(["a", "b"], "v2", "in", "out", tmp_path / "s1.json")
        s2 = write_feature_schema(["b", "a"], "v2", "in", "out", tmp_path / "s2.json")
        assert s1["feature_schema_hash"] != s2["feature_schema_hash"]


class TestPromoteModelGates:
    """Test the leakage gate logic from promote_model.py."""

    def test_leakage_gate_blocks_experimental(self):
        from promote_model import check_leakage_gate

        ok, reason = check_leakage_gate({"alias": "experimental-leakage-prone"})
        assert not ok
        assert "leakage" in reason.lower()

    def test_leakage_gate_passes_none(self):
        from promote_model import check_leakage_gate

        ok, reason = check_leakage_gate({"alias": None})
        assert ok

    def test_leakage_gate_passes_other(self):
        from promote_model import check_leakage_gate

        ok, reason = check_leakage_gate({"alias": "production-v1"})
        assert ok

    def test_quality_gates_pass(self):
        from promote_model import check_quality_gates

        metrics = {"entity_count": 100, "spearman_correlation": 0.8, "ndcg_10": 0.9}
        ok, failures = check_quality_gates(metrics)
        assert ok
        assert failures == []

    def test_quality_gates_fail_spearman(self):
        from promote_model import check_quality_gates

        metrics = {"entity_count": 100, "spearman_correlation": 0.1, "ndcg_10": 0.9}
        ok, failures = check_quality_gates(metrics)
        assert not ok
        assert any("spearman" in f for f in failures)

    def test_quality_gates_fail_entity_count(self):
        from promote_model import check_quality_gates

        metrics = {"entity_count": 10, "spearman_correlation": 0.8, "ndcg_10": 0.9}
        ok, failures = check_quality_gates(metrics)
        assert not ok
        assert any("entity_count" in f for f in failures)

    def test_quality_gates_fail_ndcg(self):
        from promote_model import check_quality_gates

        metrics = {"entity_count": 100, "spearman_correlation": 0.8, "ndcg_10": 0.2}
        ok, failures = check_quality_gates(metrics)
        assert not ok
        assert any("ndcg" in f for f in failures)
