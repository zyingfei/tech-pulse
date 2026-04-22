"""Unit tests for cleanup_phantom_entities.

Covers the core pure-Python logic (YAML loading, matcher, CSV emission,
and the --confirm gate that requires a dry-run CSV from the same day).
Database writes are simulated via monkeypatched loader/apply functions —
we explicitly do not exercise psycopg2 in unit tests.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import cleanup_phantom_entities as cpe  # noqa: E402


def _write_yaml(path: Path, literals: list[str], regexes: list[str]) -> None:
    import textwrap

    body = "stop_phrases:\n"
    for p in literals:
        body += f'  - "{p}"\n'
    body += "stop_regex:\n"
    for r in regexes:
        body += f"  - '{r}'\n"
    path.write_text(textwrap.dedent(body), encoding="utf-8")


class TestLoadStopPhrases:
    def test_reads_literals_and_regexes(self, tmp_path: Path):
        p = tmp_path / "stops.yaml"
        _write_yaml(p, ["structural query", "the database"], [r"^(the|a|an)\s+\w+$"])
        literals, regexes = cpe.load_stop_phrases(p)
        assert "structural query" in literals
        assert "the database" in literals
        assert len(regexes) == 1
        assert regexes[0].search("the api")

    def test_missing_file_raises(self, tmp_path: Path):
        with pytest.raises(FileNotFoundError):
            cpe.load_stop_phrases(tmp_path / "nope.yaml")

    def test_invalid_regex_is_skipped_with_warning(self, tmp_path: Path, capsys):
        p = tmp_path / "stops.yaml"
        _write_yaml(p, ["foo"], ["(invalid["])
        literals, regexes = cpe.load_stop_phrases(p)
        assert literals == ["foo"]
        assert regexes == []
        assert "invalid regex" in capsys.readouterr().err


class TestMatchesStop:
    def test_exact_literal(self):
        assert cpe.matches_stop("structural query", ["structural query"], [])

    def test_case_insensitive(self):
        assert cpe.matches_stop("Structural Query", ["structural query"], [])

    def test_substring_literal(self):
        # Substring match per the A3 spec — "structural query" inside a
        # larger canonical_name still flags the row as phantom.
        assert cpe.matches_stop("the structural query thing", ["structural query"], [])

    def test_no_match(self):
        assert not cpe.matches_stop("kubernetes", ["structural query"], [])

    def test_regex_match(self):
        pat = re.compile(r"^(the|a|an)\s+\w+$", re.IGNORECASE)
        assert cpe.matches_stop("The API", [], [pat])
        assert cpe.matches_stop("a framework", [], [pat])
        assert not cpe.matches_stop("api gateway", [], [pat])

    def test_empty_name(self):
        assert not cpe.matches_stop("", ["x"], [])
        assert not cpe.matches_stop(None, ["x"], [])  # type: ignore[arg-type]


class TestFindMatches:
    def test_filters_rows(self):
        rows = [
            ("k8s", "kubernetes"),
            ("ph1", "structural query"),
            ("ph2", "The API"),
            ("rel", "Redis"),
        ]
        pat = re.compile(r"^(the|a|an)\s+\w+$", re.IGNORECASE)
        out = cpe.find_matches(rows, ["structural query"], [pat])
        ids = sorted(i for i, _ in out)
        assert ids == ["ph1", "ph2"]


class TestDryRunCsv:
    def test_writes_header_and_rows(self, tmp_path: Path):
        matches = [("id1", "structural query"), ("id2", "The API")]
        path = cpe.write_dry_run(matches, tmp_path, "20260421")
        assert path.exists()
        contents = path.read_text(encoding="utf-8").splitlines()
        assert contents[0] == "id,canonical_name"
        assert "id1,structural query" in contents
        assert "id2,The API" in contents


class TestConfirmGate:
    def test_confirm_refuses_without_prior_dry_run(self, tmp_path: Path, monkeypatch):
        stops = tmp_path / "stops.yaml"
        _write_yaml(stops, ["x"], [])
        out_dir = tmp_path / "cleanup"

        # Any call to the DB path would blow up — we're verifying the gate fires first.
        monkeypatch.setattr(cpe, "_load_rows_from_db", lambda _dsn: [("a", "x")])
        monkeypatch.setattr(
            cpe,
            "_apply_suppression",
            lambda _dsn, _ids: pytest.fail("apply_suppression must not be called"),
        )

        rc = cpe.main(
            [
                "--stop-phrases",
                str(stops),
                "--output-dir",
                str(out_dir),
                "--confirm",
            ]
        )
        assert rc == 1

    def test_dry_run_then_confirm_applies(self, tmp_path: Path, monkeypatch):
        stops = tmp_path / "stops.yaml"
        _write_yaml(stops, ["structural query"], [])
        out_dir = tmp_path / "cleanup"

        db_rows = [
            ("id-phantom", "Structural Query"),
            ("id-real", "Kubernetes"),
        ]
        applied: list[list[str]] = []
        monkeypatch.setattr(cpe, "_load_rows_from_db", lambda _dsn: list(db_rows))

        def fake_apply(_dsn, ids):
            applied.append(list(ids))
            return len(ids)

        monkeypatch.setattr(cpe, "_apply_suppression", fake_apply)

        # Dry-run first.
        rc = cpe.main(
            [
                "--stop-phrases",
                str(stops),
                "--output-dir",
                str(out_dir),
            ]
        )
        assert rc == 0
        # CSV written for today.
        csvs = list(out_dir.glob("*_phantom_candidates.csv"))
        assert len(csvs) == 1
        # Only the phantom row matched.
        assert "id-phantom" in csvs[0].read_text(encoding="utf-8")
        assert "id-real" not in csvs[0].read_text(encoding="utf-8")
        assert applied == []  # no DB write on dry-run

        # --confirm now succeeds and calls apply with just the phantom ID.
        rc = cpe.main(
            [
                "--stop-phrases",
                str(stops),
                "--output-dir",
                str(out_dir),
                "--confirm",
            ]
        )
        assert rc == 0
        assert applied == [["id-phantom"]]
