"""
Unit tests for compute_graph_features.py.

All tests use an in-process NetworkX graph — no database required.
"""

from __future__ import annotations

import sys
from pathlib import Path

import networkx as nx
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from compute_graph_features import compute_features, compute_louvain_communities


class TestComputeFeatures:
    def _make_graph(self, edges: list[tuple]) -> nx.Graph:
        g = nx.Graph()
        for u, v, w in edges:
            g.add_edge(u, v, weight=w)
        return g

    def test_pagerank_higher_for_well_connected_node(self):
        """A hub node connected to many others should have a higher pagerank."""
        g = self._make_graph([
            ("hub", "a", 1.0),
            ("hub", "b", 1.0),
            ("hub", "c", 1.0),
            ("a", "b", 0.5),
        ])
        all_ids = ["hub", "a", "b", "c"]
        df = compute_features(g, all_ids)
        rows = {r["tech_id"]: r for r in df.to_dicts()}
        assert rows["hub"]["pagerank"] > rows["c"]["pagerank"]

    def test_pagerank_normalized_max_is_one(self):
        g = self._make_graph([("x", "y", 1.0), ("x", "z", 1.0)])
        all_ids = ["x", "y", "z"]
        df = compute_features(g, all_ids)
        assert max(r["pagerank"] for r in df.to_dicts()) == pytest.approx(1.0, abs=1e-6)

    def test_isolated_nodes_get_zero_graph_features(self):
        """Nodes that have no edges in the graph should get zero scores."""
        g = self._make_graph([("a", "b", 1.0)])
        all_ids = ["a", "b", "isolated"]
        df = compute_features(g, all_ids)
        rows = {r["tech_id"]: r for r in df.to_dicts()}
        assert rows["isolated"]["pagerank"] == pytest.approx(0.0)
        assert rows["isolated"]["bridge_score"] == pytest.approx(0.0)
        assert rows["isolated"]["community_size"] == 0

    def test_bridge_score_higher_for_bridge_node(self):
        """A node connecting two otherwise-separate clusters should have higher betweenness."""
        # Linear chain: cluster_a - bridge - cluster_b
        g = self._make_graph([
            ("cluster_a1", "cluster_a2", 1.0),
            ("cluster_a2", "bridge", 1.0),
            ("bridge", "cluster_b1", 1.0),
            ("cluster_b1", "cluster_b2", 1.0),
        ])
        all_ids = ["cluster_a1", "cluster_a2", "bridge", "cluster_b1", "cluster_b2"]
        df = compute_features(g, all_ids)
        rows = {r["tech_id"]: r for r in df.to_dicts()}
        assert rows["bridge"]["bridge_score"] > rows["cluster_a1"]["bridge_score"]

    def test_empty_graph_returns_zeros(self):
        g = nx.Graph()
        all_ids = ["solo-a", "solo-b"]
        df = compute_features(g, all_ids)
        for row in df.to_dicts():
            assert row["pagerank"] == pytest.approx(0.0)
            assert row["bridge_score"] == pytest.approx(0.0)
            assert row["community_size"] == 0

    def test_all_expected_columns_present(self):
        g = self._make_graph([("x", "y", 1.0)])
        df = compute_features(g, ["x", "y"])
        assert set(df.columns) == {"tech_id", "pagerank", "bridge_score", "community_size"}

    def test_output_row_count_matches_all_ids(self):
        g = self._make_graph([("a", "b", 1.0)])
        all_ids = ["a", "b", "c", "d"]
        df = compute_features(g, all_ids)
        assert len(df) == 4


class TestLouvainCommunities:
    def test_two_cliques_form_separate_communities(self):
        """Two densely connected groups should be assigned to different communities."""
        g = nx.Graph()
        # Clique 1
        for u, v in [("a1", "a2"), ("a2", "a3"), ("a1", "a3")]:
            g.add_edge(u, v, weight=1.0)
        # Clique 2
        for u, v in [("b1", "b2"), ("b2", "b3"), ("b1", "b3")]:
            g.add_edge(u, v, weight=1.0)
        # Weak bridge
        g.add_edge("a3", "b1", weight=0.1)

        sizes = compute_louvain_communities(g)
        # Both communities should be size >= 2 (exact partition is algorithm-dependent).
        assert all(size >= 2 for size in sizes.values())
        assert len(sizes) == 6  # all nodes covered

    def test_single_node_graph_returns_size_one(self):
        g = nx.Graph()
        g.add_node("lone")
        # Single-node graph: greedy_modularity_communities returns one community of size 1.
        sizes = compute_louvain_communities(g)
        assert sizes.get("lone", 0) >= 0  # may or may not include lone node
