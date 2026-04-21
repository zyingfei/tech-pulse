"""Unit tests for ingest_curated.normalize_entries + load_seed_file."""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import ingest_curated as ic  # noqa: E402


class TestNormalizeEntries:
    def test_happy_path(self):
        rows = ic.normalize_entries(
            [
                {
                    "canonical_name": "open-container-initiative",
                    "display_name": "Open Container Initiative",
                    "description": "Container spec.",
                    "type": "spec",
                    "aliases": ["OCI", "OCI Spec"],
                }
            ]
        )
        assert len(rows) == 1
        r = rows[0]
        assert r["canonical_name"] == "open-container-initiative"
        assert r["display_name"] == "Open Container Initiative"
        assert r["aliases"] == "OCI|OCI Spec"
        assert r["type"] == "spec"

    def test_missing_canonical_name_is_skipped(self, capsys):
        rows = ic.normalize_entries(
            [{"display_name": "Foo"}, {"canonical_name": "bar", "display_name": "Bar"}]
        )
        assert [r["canonical_name"] for r in rows] == ["bar"]

    def test_missing_display_name_is_skipped(self):
        rows = ic.normalize_entries([{"canonical_name": "foo"}])
        assert rows == []

    def test_non_list_aliases_becomes_empty_string(self):
        rows = ic.normalize_entries(
            [{"canonical_name": "foo", "display_name": "Foo", "aliases": "just-a-string"}]
        )
        assert rows[0]["aliases"] == ""

    def test_whitespace_stripped_from_aliases(self):
        rows = ic.normalize_entries(
            [{"canonical_name": "foo", "display_name": "Foo", "aliases": [" a ", "", "b"]}]
        )
        # Empty-after-strip aliases are dropped.
        assert rows[0]["aliases"] == "a|b"


class TestLoadSeedFile:
    def test_returns_empty_list_when_missing(self, tmp_path):
        result = ic.load_seed_file(tmp_path / "does-not-exist.yaml")
        assert result == []

    def test_loads_yaml_list(self, tmp_path):
        p = tmp_path / "seeds.yaml"
        p.write_text(
            "- canonical_name: foo\n"
            "  display_name: Foo\n"
            "- canonical_name: bar\n"
            "  display_name: Bar\n"
        )
        result = ic.load_seed_file(p)
        assert len(result) == 2
        assert result[0]["canonical_name"] == "foo"

    def test_rejects_non_list_top_level(self, tmp_path):
        p = tmp_path / "bad.yaml"
        p.write_text("not_a_list: true\n")
        with pytest.raises(ValueError, match="Expected a list"):
            ic.load_seed_file(p)
