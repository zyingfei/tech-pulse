"""Unit tests for _coverage.py + coverage_gate.py."""

from __future__ import annotations

import json
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import coverage_gate  # noqa: E402
from _coverage import (  # noqa: E402
    CoverageGateError,
    assert_required_sources,
    reset_coverage,
    summarize_coverage,
    write_coverage,
)


class TestWriteCoverageRoundTrip:
    def test_round_trip(self):
        """All fields make it to disk and load back exactly."""
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            min_ts = datetime(2006, 10, 9, 18, 21, 51, tzinfo=timezone.utc)
            max_ts = datetime(2023, 6, 5, 23, 47, 0, tzinfo=timezone.utc)
            path = write_coverage(
                source="hn",
                run_id="pipeline-20260421-abc",
                rows_ingested=4123456,
                entities_covered=18207,
                observed_at_min=min_ts,
                observed_at_max=max_ts,
                coverage_dir=cov_dir,
            )
            assert path == cov_dir / "hn.json"
            with open(path) as f:
                data = json.load(f)
            assert data["source"] == "hn"
            assert data["run_id"] == "pipeline-20260421-abc"
            assert data["rows_ingested"] == 4123456
            assert data["entities_covered"] == 18207
            # Accept either Z or +00:00 — we emit Z, but tolerate either.
            assert data["observed_at_min"].startswith("2006-10-09T18:21:51")
            assert data["observed_at_max"].startswith("2023-06-05T23:47:00")
            assert "available_at" in data

    def test_none_observed_ats_emit_null(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = write_coverage(
                source="empty",
                run_id=None,
                rows_ingested=0,
                entities_covered=None,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=Path(tmp),
            )
            with open(path) as f:
                data = json.load(f)
            assert data["run_id"] is None
            assert data["entities_covered"] is None
            assert data["observed_at_min"] is None
            assert data["observed_at_max"] is None

    def test_naive_datetime_gets_utc(self):
        """A naive datetime is treated as UTC (no timezone information is
        lost silently)."""
        with tempfile.TemporaryDirectory() as tmp:
            path = write_coverage(
                source="hn",
                run_id=None,
                rows_ingested=1,
                entities_covered=None,
                observed_at_min=datetime(2024, 1, 1, 12, 0, 0),
                observed_at_max=datetime(2024, 1, 1, 12, 0, 0),
                coverage_dir=Path(tmp),
            )
            with open(path) as f:
                data = json.load(f)
            assert "2024-01-01T12:00:00" in data["observed_at_min"]

    def test_overwrite_same_source(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            write_coverage(
                source="hn",
                run_id="run-1",
                rows_ingested=100,
                entities_covered=10,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=cov_dir,
            )
            write_coverage(
                source="hn",
                run_id="run-2",
                rows_ingested=200,
                entities_covered=20,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=cov_dir,
            )
            with open(cov_dir / "hn.json") as f:
                data = json.load(f)
            assert data["run_id"] == "run-2"
            assert data["rows_ingested"] == 200


class TestSummarize:
    def test_summarize_aggregates_sources(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            for source, rows in (("hn", 100), ("gh_archive", 50), ("hn_mentions", 25)):
                write_coverage(
                    source=source,
                    run_id="r",
                    rows_ingested=rows,
                    entities_covered=None,
                    observed_at_min=None,
                    observed_at_max=None,
                    coverage_dir=cov_dir,
                )
            summary = summarize_coverage(cov_dir)
            assert set(summary["sources"].keys()) == {"hn", "gh_archive", "hn_mentions"}
            assert summary["sources"]["hn"]["rows_ingested"] == 100

    def test_summary_file_written(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            write_coverage(
                source="hn",
                run_id=None,
                rows_ingested=1,
                entities_covered=None,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=cov_dir,
            )
            summarize_coverage(cov_dir)
            assert (cov_dir / "_summary.json").exists()

    def test_summary_excludes_itself(self):
        """After summarize, _summary.json exists but is NOT listed as a source."""
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            write_coverage(
                source="hn",
                run_id=None,
                rows_ingested=1,
                entities_covered=None,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=cov_dir,
            )
            summary = summarize_coverage(cov_dir)
            # Second call reads its own output but must not include it.
            summary2 = summarize_coverage(cov_dir)
            assert "_summary" not in summary["sources"]
            assert "_summary" not in summary2["sources"]
            assert set(summary2["sources"].keys()) == {"hn"}

    def test_empty_dir_returns_empty_sources(self):
        with tempfile.TemporaryDirectory() as tmp:
            summary = summarize_coverage(Path(tmp))
            assert summary["sources"] == {}


class TestAssertRequiredSources:
    def _seed(self, cov_dir: Path, source: str, rows: int) -> None:
        write_coverage(
            source=source,
            run_id=None,
            rows_ingested=rows,
            entities_covered=None,
            observed_at_min=None,
            observed_at_max=None,
            coverage_dir=cov_dir,
        )

    def test_all_required_present_and_nonempty(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            self._seed(cov_dir, "hn", 100)
            self._seed(cov_dir, "hn_mentions", 42)
            # no exception
            assert_required_sources(["hn", "hn_mentions"], coverage_dir=cov_dir) is None

    def test_missing_required_raises(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            self._seed(cov_dir, "hn", 100)
            with pytest.raises(CoverageGateError, match="hn_mentions"):
                assert_required_sources(["hn", "hn_mentions"], coverage_dir=cov_dir)

    def test_zero_rows_raises(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            self._seed(cov_dir, "hn", 100)
            self._seed(cov_dir, "hn_mentions", 0)
            with pytest.raises(CoverageGateError, match="hn_mentions"):
                assert_required_sources(["hn", "hn_mentions"], coverage_dir=cov_dir)

    def test_empty_required_list_passes(self):
        """No required sources → gate is a no-op (smoke profile case)."""
        with tempfile.TemporaryDirectory() as tmp:
            assert_required_sources([], coverage_dir=Path(tmp)) is None

    def test_corrupt_json_raises(self):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            cov_dir.mkdir(exist_ok=True)
            (cov_dir / "hn.json").write_text("{not valid json}")
            with pytest.raises(CoverageGateError, match="hn"):
                assert_required_sources(["hn"], coverage_dir=cov_dir)


class TestResetCoverage:
    def test_reset_clears_dir(self):
        with tempfile.TemporaryDirectory() as tmp:
            # Use a subdir so tmp itself (which the context manager owns) stays.
            cov_dir = Path(tmp) / "coverage"
            write_coverage(
                source="hn",
                run_id=None,
                rows_ingested=1,
                entities_covered=None,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=cov_dir,
            )
            assert (cov_dir / "hn.json").exists()
            reset_coverage(cov_dir)
            assert not cov_dir.exists()

    def test_reset_missing_dir_is_noop(self):
        with tempfile.TemporaryDirectory() as tmp:
            missing = Path(tmp) / "does-not-exist"
            # No exception — resetting a non-existent dir is a no-op.
            reset_coverage(missing)
            assert not missing.exists()


class TestCoverageGateEnvParsing:
    def test_unset_falls_back_to_defaults(self):
        assert coverage_gate._parse_required(None) == list(coverage_gate.DEFAULT_REQUIRED)

    def test_empty_string_returns_empty(self):
        """Explicit empty string is the 'disable gate' signal."""
        assert coverage_gate._parse_required("") == []

    def test_whitespace_string_returns_empty(self):
        assert coverage_gate._parse_required("   ") == []

    def test_csv_parsed(self):
        assert coverage_gate._parse_required("hn,hn_mentions,gh_archive") == [
            "hn",
            "hn_mentions",
            "gh_archive",
        ]

    def test_csv_tolerates_whitespace(self):
        assert coverage_gate._parse_required("hn, hn_mentions , gh_archive") == [
            "hn",
            "hn_mentions",
            "gh_archive",
        ]


class TestCoverageGateMain:
    """Integration tests for the gate script's exit codes."""

    def test_passes_when_required_sources_ok(self, monkeypatch):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            for source in ("hn", "hn_mentions"):
                write_coverage(
                    source=source,
                    run_id=None,
                    rows_ingested=100,
                    entities_covered=None,
                    observed_at_min=None,
                    observed_at_max=None,
                    coverage_dir=cov_dir,
                )
            # Redirect the module's DATA_DIR → cov_dir so summarize + assert both read here.
            import _coverage
            monkeypatch.setattr(_coverage, "DATA_DIR", cov_dir.parent)
            monkeypatch.setattr(
                _coverage,
                "_resolve_dir",
                lambda d: cov_dir if d is None else Path(d),
            )
            monkeypatch.delenv("PIPELINE_REQUIRED_SOURCES", raising=False)
            monkeypatch.delenv("TECHPULSE_CORPUS_PROFILE", raising=False)
            assert coverage_gate.main() == 0

    def test_fails_on_missing_required_source(self, monkeypatch, capsys):
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            write_coverage(
                source="hn",
                run_id=None,
                rows_ingested=100,
                entities_covered=None,
                observed_at_min=None,
                observed_at_max=None,
                coverage_dir=cov_dir,
            )
            # hn_mentions deliberately missing.
            import _coverage
            monkeypatch.setattr(
                _coverage,
                "_resolve_dir",
                lambda d: cov_dir if d is None else Path(d),
            )
            monkeypatch.delenv("PIPELINE_REQUIRED_SOURCES", raising=False)
            monkeypatch.delenv("TECHPULSE_CORPUS_PROFILE", raising=False)
            assert coverage_gate.main() == 1
            err = capsys.readouterr().err
            assert "hn_mentions" in err

    def test_smoke_profile_skips_defaults(self, monkeypatch):
        """Smoke profile with no explicit required list → pass trivially."""
        with tempfile.TemporaryDirectory() as tmp:
            cov_dir = Path(tmp)
            # No coverage files at all.
            import _coverage
            monkeypatch.setattr(
                _coverage,
                "_resolve_dir",
                lambda d: cov_dir if d is None else Path(d),
            )
            monkeypatch.setenv("TECHPULSE_CORPUS_PROFILE", "smoke")
            monkeypatch.delenv("PIPELINE_REQUIRED_SOURCES", raising=False)
            assert coverage_gate.main() == 0
