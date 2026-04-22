"""Unit tests for extract_comention_edges.

Covers the A2 changes:
1. The loosened MIN_SOURCE_COUNT gate — curated-backed or Wikidata-backed
   entities bypass the source-count floor.
2. The homelab_full edge publication cap — exceeding it fails the step;
   smoke/homelab_small warn and continue.
"""

from __future__ import annotations

import sys
from pathlib import Path

import polars as pl
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import extract_comention_edges as ece  # noqa: E402


def _write_snapshot(path: Path, rows: list[dict]) -> None:
    pl.DataFrame(rows).write_parquet(path)


def _write_hn(path: Path, titles: list[str]) -> None:
    pl.DataFrame({"title": titles}).write_parquet(path)


class TestSourceCountGate:
    def test_curated_single_source_entity_survives(self, tmp_path: Path, monkeypatch):
        """A curated canonical appearing in only one source must NOT be filtered out."""
        # Snapshot: two entities. "Kubernetes" appears in only 'wikidata' but is a
        # curated canonical. "randomword" appears only in 'depsdev' with no seed.
        # The loosened gate should admit Kubernetes but skip randomword.
        snapshot = tmp_path / "snapshot.parquet"
        _write_snapshot(
            snapshot,
            [
                {
                    "entity_id": "e-k8s",
                    "canonical_name": "kubernetes",
                    "display_name": "Kubernetes",
                    "aliases": ["k8s"],
                    "source_count": 1,
                    "sources": ["wikidata"],
                    "source_records": ["wikidata:Q1125413"],
                },
                {
                    "entity_id": "e-random",
                    "canonical_name": "randomword",
                    "display_name": "randomword",
                    "aliases": [],
                    "source_count": 1,
                    "sources": ["depsdev"],
                    "source_records": ["depsdev:npm:randomword"],
                },
            ],
        )

        curated = {"kubernetes"}
        ci_df, cs_df, _, phrase_df = ece._build_lookup(snapshot, curated)

        # Kubernetes survives (via curated seed).
        admitted = set(ci_df["entity_id"].to_list()) | set(cs_df["entity_id"].to_list())
        admitted |= set(phrase_df["entity_id"].to_list())
        assert "e-k8s" in admitted
        # randomword is gated out.
        assert "e-random" not in admitted

    def test_wikidata_single_source_entity_survives(self, tmp_path: Path):
        """A Wikidata-backed single-source entity must bypass the gate."""
        snapshot = tmp_path / "snapshot.parquet"
        _write_snapshot(
            snapshot,
            [
                {
                    "entity_id": "e-obscure",
                    "canonical_name": "obscuretech",
                    "display_name": "ObscureTech",
                    "aliases": [],
                    "source_count": 1,
                    "sources": ["wikidata"],
                    "source_records": ["wikidata:Q99999"],
                },
            ],
        )

        # No curated seeds at all.
        ci_df, cs_df, _, phrase_df = ece._build_lookup(snapshot, set())

        admitted = set(ci_df["entity_id"].to_list()) | set(cs_df["entity_id"].to_list())
        admitted |= set(phrase_df["entity_id"].to_list())
        assert "e-obscure" in admitted

    def test_two_source_non_wikidata_entity_survives(self, tmp_path: Path):
        """An entity with source_count>=2 is always admitted (pre-existing behavior)."""
        snapshot = tmp_path / "snapshot.parquet"
        _write_snapshot(
            snapshot,
            [
                {
                    "entity_id": "e-spark",
                    "canonical_name": "spark",
                    "display_name": "Spark",
                    "aliases": [],
                    "source_count": 2,
                    "sources": ["github", "depsdev"],
                    "source_records": ["github:apache/spark", "depsdev:maven:org.apache.spark"],
                },
            ],
        )

        ci_df, cs_df, _, phrase_df = ece._build_lookup(snapshot, set())

        admitted = set(ci_df["entity_id"].to_list()) | set(cs_df["entity_id"].to_list())
        admitted |= set(phrase_df["entity_id"].to_list())
        assert "e-spark" in admitted

    def test_single_source_no_provenance_is_skipped(self, tmp_path: Path):
        """Without curated OR wikidata backing, single-source entities stay gated."""
        snapshot = tmp_path / "snapshot.parquet"
        _write_snapshot(
            snapshot,
            [
                {
                    "entity_id": "e-junk",
                    "canonical_name": "junk",
                    "display_name": "junk",
                    "aliases": [],
                    "source_count": 1,
                    "sources": ["depsdev"],
                    "source_records": ["depsdev:npm:junk"],
                },
            ],
        )

        ci_df, cs_df, _, phrase_df = ece._build_lookup(snapshot, set())

        admitted = set(ci_df["entity_id"].to_list()) | set(cs_df["entity_id"].to_list())
        admitted |= set(phrase_df["entity_id"].to_list())
        assert "e-junk" not in admitted


class TestLoadCuratedCanonicals:
    def test_reads_yaml(self, tmp_path: Path):
        path = tmp_path / "curated.yaml"
        path.write_text(
            """
aliases:
  - canonical: "Amazon Web Services"
    aliases: ["AWS"]
  - canonical: "Kubernetes"
    aliases: ["k8s"]
""",
            encoding="utf-8",
        )
        out = ece._load_curated_canonicals(path)
        assert "amazon web services" in out
        assert "kubernetes" in out

    def test_missing_file_returns_empty(self, tmp_path: Path):
        out = ece._load_curated_canonicals(tmp_path / "does-not-exist.yaml")
        assert out == set()


class TestEdgeCap:
    def test_homelab_full_fails_when_cap_exceeded(self):
        over = ece.EDGE_PUBLICATION_CAP + 1
        with pytest.raises(ece.EdgeCapExceededError):
            ece._enforce_edge_cap(over, "homelab_full")

    def test_homelab_full_under_cap_passes(self):
        ece._enforce_edge_cap(ece.EDGE_PUBLICATION_CAP, "homelab_full")
        ece._enforce_edge_cap(0, "homelab_full")

    def test_smoke_only_warns(self, capsys):
        over = ece.EDGE_PUBLICATION_CAP + 1
        ece._enforce_edge_cap(over, "smoke")
        captured = capsys.readouterr()
        assert "WARNING" in captured.out

    def test_homelab_small_only_warns(self, capsys):
        over = ece.EDGE_PUBLICATION_CAP + 1
        ece._enforce_edge_cap(over, "homelab_small")
        captured = capsys.readouterr()
        assert "WARNING" in captured.out
