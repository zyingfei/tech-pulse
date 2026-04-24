"""Unit tests for load_postgres._load_curated_technologies."""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import load_postgres  # noqa: E402


def _write_seed(path: Path) -> None:
    path.write_text(
        """
technologies:
  - canonical_name: "Meta Platforms"
    description: "Owner of Facebook, Instagram, WhatsApp."
    homepage_url: "https://about.meta.com/"
    aliases: ["Meta", "meta"]
  - canonical_name: "Apple Inc."
    description: "Designer of iPhone and Mac."
    homepage_url: "https://www.apple.com/"
    aliases: ["AI", "Apple"]
""".lstrip()
    )


def test_load_curated_technologies_upserts_expected_rows(tmp_path, monkeypatch):
    _write_seed(tmp_path / "curated_technologies.yaml")
    monkeypatch.setenv("TECHPULSE_SEEDS_DIR", str(tmp_path))

    calls = []

    def fake_execute_values(cur, sql, rows):
        calls.append((sql, list(rows)))

    monkeypatch.setattr(load_postgres, "execute_values", fake_execute_values)

    loaded_ids = load_postgres._load_curated_technologies(cur=object())

    assert loaded_ids == {"meta-platforms", "apple-inc"}
    assert len(calls) == 2

    tech_sql, tech_rows = calls[0]
    assert "INSERT INTO technology" in tech_sql
    assert "ON CONFLICT (id) DO UPDATE" in tech_sql
    assert (
        "meta-platforms",
        "meta-platforms",
        "Meta Platforms",
        "Owner of Facebook, Instagram, WhatsApp.",
        "https://about.meta.com/",
        0.5,
    ) in tech_rows
    assert (
        "apple-inc",
        "apple-inc",
        "Apple Inc.",
        "Designer of iPhone and Mac.",
        "https://www.apple.com/",
        0.5,
    ) in tech_rows

    alias_sql, alias_rows = calls[1]
    assert "INSERT INTO technology_alias" in alias_sql
    assert "ON CONFLICT (tech_id, alias) DO UPDATE" in alias_sql
    assert (
        "meta-platforms",
        "Meta",
        "curated_bootstrap",
        "canonical",
        "body_allowed",
        True,
        "approved",
    ) in alias_rows
    assert (
        "apple-inc",
        "AI",
        "curated_bootstrap",
        "canonical",
        "body_allowed",
        True,
        "approved",
    ) in alias_rows


def test_load_curated_technologies_missing_file_is_noop(tmp_path, monkeypatch):
    monkeypatch.setenv("TECHPULSE_SEEDS_DIR", str(tmp_path))

    calls = []

    def fake_execute_values(cur, sql, rows):
        calls.append((sql, list(rows)))

    monkeypatch.setattr(load_postgres, "execute_values", fake_execute_values)

    loaded_ids = load_postgres._load_curated_technologies(cur=object())

    assert loaded_ids == set()
    assert calls == []


def test_load_curated_technologies_is_idempotent(tmp_path, monkeypatch):
    _write_seed(tmp_path / "curated_technologies.yaml")
    monkeypatch.setenv("TECHPULSE_SEEDS_DIR", str(tmp_path))

    tech_rows = {}
    alias_rows = {}

    def fake_execute_values(cur, sql, rows):
        if "INSERT INTO technology_alias" in sql:
            for row in rows:
                alias_rows[(row[0], row[1])] = row
        else:
            for row in rows:
                tech_rows[row[0]] = row

    monkeypatch.setattr(load_postgres, "execute_values", fake_execute_values)

    first_ids = load_postgres._load_curated_technologies(cur=object())
    second_ids = load_postgres._load_curated_technologies(cur=object())

    assert first_ids == second_ids == {"meta-platforms", "apple-inc"}
    assert set(tech_rows) == {"meta-platforms", "apple-inc"}
    assert set(alias_rows) == {
        ("meta-platforms", "Meta"),
        ("meta-platforms", "meta"),
        ("apple-inc", "AI"),
        ("apple-inc", "Apple"),
    }
