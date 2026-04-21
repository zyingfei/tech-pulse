"""Tests for compute_embeddings.py — text building and similarity computation."""

import numpy as np
import pytest

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from compute_embeddings import build_texts, EMBEDDING_DIM


class TestBuildTexts:
    def test_name_and_description(self):
        techs = [{"id": "1", "name": "Rust", "description": "A systems programming language"}]
        texts = build_texts(techs)
        assert texts == ["Rust: A systems programming language"]

    def test_name_only(self):
        techs = [{"id": "1", "name": "Rust", "description": ""}]
        texts = build_texts(techs)
        assert texts == ["Rust"]

    def test_description_whitespace_only(self):
        techs = [{"id": "1", "name": "Go", "description": "   "}]
        texts = build_texts(techs)
        assert texts == ["Go"]

    def test_multiple_entities(self):
        techs = [
            {"id": "1", "name": "Rust", "description": "Systems lang"},
            {"id": "2", "name": "Go", "description": ""},
            {"id": "3", "name": "Python", "description": "High-level language"},
        ]
        texts = build_texts(techs)
        assert len(texts) == 3
        assert texts[0] == "Rust: Systems lang"
        assert texts[1] == "Go"
        assert texts[2] == "Python: High-level language"

    def test_empty_list(self):
        assert build_texts([]) == []


class TestSemanticSimilarity:
    """Test the cosine similarity computation logic extracted for testability."""

    def test_normalized_embeddings_dot_product_is_cosine(self):
        """L2-normalized vectors: dot product == cosine similarity."""
        a = np.array([1.0, 0.0, 0.0], dtype=np.float32)
        b = np.array([0.0, 1.0, 0.0], dtype=np.float32)
        sim = float(a @ b)
        assert sim == pytest.approx(0.0)  # orthogonal

    def test_identical_vectors_have_similarity_one(self):
        v = np.random.randn(EMBEDDING_DIM).astype(np.float32)
        v = v / np.linalg.norm(v)
        sim = float(v @ v)
        assert sim == pytest.approx(1.0, abs=1e-5)

    def test_top_k_neighbor_computation(self):
        """Validate the top-K neighbor averaging logic."""
        n = 20
        K = 5
        np.random.seed(42)
        embeddings = np.random.randn(n, EMBEDDING_DIM).astype(np.float32)
        # Normalize
        norms = np.linalg.norm(embeddings, axis=1, keepdims=True)
        embeddings = embeddings / norms

        # Compute for entity 0
        sims = embeddings[0] @ embeddings.T
        sims[0] = -1.0  # exclude self
        top_k_sims = np.partition(sims, -K)[-K:]
        avg_sim = float(np.mean(top_k_sims))

        # Should be in reasonable range
        assert -1.0 <= avg_sim <= 1.0
        # With random 384-dim vectors, avg similarity should be near 0
        assert abs(avg_sim) < 0.5

    def test_min_max_normalization(self):
        """Test that min-max normalization produces [0, 1] range."""
        scores = {"a": 0.3, "b": 0.5, "c": 0.8}
        max_sim = max(scores.values())
        min_sim = min(scores.values())
        sim_range = max_sim - min_sim

        normalized = {k: (v - min_sim) / sim_range for k, v in scores.items()}

        assert normalized["a"] == pytest.approx(0.0)
        assert normalized["c"] == pytest.approx(1.0)
        assert 0.0 <= normalized["b"] <= 1.0


class TestEmbeddingDim:
    def test_dimension_matches_schema(self):
        """Ensure EMBEDDING_DIM matches technology_embedding.vector(384)."""
        assert EMBEDDING_DIM == 384
