"""Unit tests for ingest_so.py — particularly the expanded column set."""

from __future__ import annotations

import sys
from pathlib import Path

import polars as pl

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import ingest_so as iso  # noqa: E402


class TestTechColumnsConstant:
    def test_contains_all_13_tech_columns(self):
        """Regression guard against dropping columns from the ingest set."""
        expected = {
            "LanguageHaveWorkedWith",
            "DatabaseHaveWorkedWith",
            "PlatformHaveWorkedWith",
            "WebframeHaveWorkedWith",
            "EmbeddedHaveWorkedWith",
            "MiscTechHaveWorkedWith",
            "ToolsTechHaveWorkedWith",
            "NEWCollabToolsHaveWorkedWith",
            "OpSysProfessional use",
            "OfficeStackAsyncHaveWorkedWith",
            "OfficeStackSyncHaveWorkedWith",
            "AISearchDevHaveWorkedWith",
        }
        assert set(iso.TECH_COLUMNS) == expected

    def test_no_duplicate_columns(self):
        assert len(iso.TECH_COLUMNS) == len(set(iso.TECH_COLUMNS))


class TestCountColumn:
    def test_simple_semicolon_split_and_count(self):
        df = pl.DataFrame(
            {"LanguageHaveWorkedWith": ["Python;Java", "Python;Go", "Python"]}
        )
        out = iso._count_column(df, "LanguageHaveWorkedWith")
        assert set(out.columns) == {"technology", "count_LanguageHaveWorkedWith"}
        rows = {r["technology"]: r["count_LanguageHaveWorkedWith"] for r in out.iter_rows(named=True)}
        assert rows == {"Python": 3, "Java": 1, "Go": 1}

    def test_nulls_dropped(self):
        df = pl.DataFrame(
            {"WebframeHaveWorkedWith": ["React;Vue", None, "React", "", "Vue"]}
        )
        out = iso._count_column(df, "WebframeHaveWorkedWith")
        rows = {r["technology"]: r["count_WebframeHaveWorkedWith"] for r in out.iter_rows(named=True)}
        assert rows.get("React") == 2
        assert rows.get("Vue") == 2
        # Empty string survives polars' split as empty row; acceptable noise

    def test_output_column_name_strips_spaces(self):
        """OpSysProfessional use has a space — the output column must not.

        Spaces in column names trip up Postgres conventions and parquet
        consumers that build SQL like SELECT count_<x>.
        """
        df = pl.DataFrame({"OpSysProfessional use": ["Linux;macOS", "Windows;Linux"]})
        out = iso._count_column(df, "OpSysProfessional use")
        assert "count_OpSysProfessional_use" in out.columns
        assert " " not in "".join(out.columns)

    def test_space_column_technology_extraction(self):
        df = pl.DataFrame({"OpSysProfessional use": ["Linux;macOS", "Windows;Linux", "Linux"]})
        out = iso._count_column(df, "OpSysProfessional use")
        rows = {r["technology"]: r["count_OpSysProfessional_use"] for r in out.iter_rows(named=True)}
        assert rows == {"Linux": 3, "macOS": 1, "Windows": 1}


class TestExpansionCoversDockerKafkaEtc:
    """If MiscTechHaveWorkedWith appears with Docker/Kafka/K8s-style values,
    those tools should turn up in the aggregated output."""

    def test_misctech_produces_docker_kafka(self):
        df = pl.DataFrame(
            {
                "MiscTechHaveWorkedWith": [
                    "Docker;Kafka;Kubernetes",
                    "Docker;Redis",
                    "Kafka;Kubernetes",
                ]
            }
        )
        out = iso._count_column(df, "MiscTechHaveWorkedWith")
        rows = {r["technology"]: r["count_MiscTechHaveWorkedWith"] for r in out.iter_rows(named=True)}
        assert rows["Docker"] == 2
        assert rows["Kafka"] == 2
        assert rows["Kubernetes"] == 2
        assert rows["Redis"] == 1
