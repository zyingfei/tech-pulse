"""Unit tests for load_postgres._load_curated_technologies."""

from __future__ import annotations

import sys
from pathlib import Path

import yaml

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import load_postgres  # noqa: E402


def _write_seed(path: Path) -> None:
    path.write_text(
        """
technologies:
  - canonical_name: "Meta Platforms"
    entity_type: company
    description: "Owner of Facebook, Instagram, WhatsApp."
    homepage_url: "https://about.meta.com/"
    aliases: ["Meta", "meta"]
  - canonical_name: "Apple Inc."
    entity_type: company
    description: "Designer of iPhone and Mac."
    homepage_url: "https://www.apple.com/"
    aliases: ["AI", "Apple"]
""".lstrip()
    )


def test_repository_curated_technologies_seed_has_expected_coverage():
    seed_path = (
        Path(__file__).resolve().parents[2]
        / "data"
        / "seeds"
        / "curated_technologies.yaml"
    )

    doc = yaml.safe_load(seed_path.read_text()) or {}
    entries = doc.get("technologies") or []
    canonicals = [
        (entry.get("canonical_name") or "").strip()
        for entry in entries
        if entry.get("canonical_name")
    ]
    slugs = [load_postgres._slugify_canonical_name(canonical) for canonical in canonicals]
    required_canonicals = {
        "Airbnb",
        "Atlassian",
        "Cloudflare",
        "Cohere",
        "GitLab",
        "Groq",
        "Hugging Face",
        "LangChain",
        "Mistral AI",
        "Palantir",
        "PyTorch",
        "SambaNova",
        "Shopify",
        "Snowflake",
        "TensorFlow",
    }

    assert len(entries) >= 30
    assert required_canonicals.issubset(set(canonicals))
    assert len(canonicals) == len({canonical.lower() for canonical in canonicals})
    assert len(slugs) == len(set(slugs))
    assert all((entry.get("entity_type") or "").strip() for entry in entries)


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
        0.85,
    ) in tech_rows
    assert (
        "apple-inc",
        "apple-inc",
        "Apple Inc.",
        "Designer of iPhone and Mac.",
        "https://www.apple.com/",
        0.85,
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


def test_load_curated_technologies_reuses_existing_tech_id_by_lower_name(
    tmp_path, monkeypatch
):
    """If Wikidata already landed "Databricks" under a slug like `databricks`,
    loading the seed must NOT try to INSERT a second row (uq_technology_lower_name
    collision). Instead, alias rows should attach to the existing tech_id.
    """
    (tmp_path / "curated_technologies.yaml").write_text(
        """
technologies:
  - canonical_name: "Databricks"
    description: "seed desc should not clobber."
    homepage_url: "https://www.databricks.com/"
    aliases: ["databricks"]
  - canonical_name: "Anthropic"
    description: "Claude lab"
    homepage_url: "https://www.anthropic.com/"
    aliases: ["anthropic"]
""".lstrip()
    )
    monkeypatch.setenv("TECHPULSE_SEEDS_DIR", str(tmp_path))

    class StubCur:
        def __init__(self):
            self.executed = []
            self._next_fetchall = [
                # Existing-row lookup returns one match: Databricks is already
                # in the catalog under tech_id "databricks-inc".
                [("databricks-inc", "Databricks", "databricks-inc")],
            ]
            self._next_fetchone = [(False,)]  # no technology.source column

        def execute(self, sql, params=None):
            self.executed.append(("execute", sql, params))

        def fetchall(self):
            return self._next_fetchall.pop(0) if self._next_fetchall else []

        def fetchone(self):
            return self._next_fetchone.pop(0) if self._next_fetchone else None

    calls: list[tuple[str, list]] = []

    def fake_execute_values(cur, sql, rows):
        calls.append((sql, list(rows)))

    monkeypatch.setattr(load_postgres, "execute_values", fake_execute_values)

    loaded_ids = load_postgres._load_curated_technologies(cur=StubCur())

    # Anthropic was NOT in the lookup so we insert it; Databricks WAS so we don't.
    assert "anthropic" in loaded_ids
    assert "databricks-inc" in loaded_ids, (
        "must reuse the existing databricks-inc id, not try to insert a new "
        "row that would collide on lower(name)"
    )
    # Exactly one technology INSERT (anthropic) + one alias INSERT (both).
    tech_inserts = [c for c in calls if "INSERT INTO technology\n" in c[0]]
    assert len(tech_inserts) == 1
    inserted_ids = {row[0] for row in tech_inserts[0][1]}
    assert inserted_ids == {"anthropic"}, (
        f"only the unseen entity should be inserted, got {inserted_ids}"
    )
    alias_inserts = [c for c in calls if "INSERT INTO technology_alias" in c[0]]
    assert len(alias_inserts) == 1
    alias_tech_ids = {row[0] for row in alias_inserts[0][1]}
    assert alias_tech_ids == {"databricks-inc", "anthropic"}, (
        "aliases should point at the existing tech_id for Databricks, not the slug"
    )


def test_load_curated_technologies_passes_entity_type_when_column_exists(
    tmp_path, monkeypatch
):
    _write_seed(tmp_path / "curated_technologies.yaml")
    monkeypatch.setenv("TECHPULSE_SEEDS_DIR", str(tmp_path))

    class StubCur:
        def execute(self, sql, params=None):
            pass

        def fetchall(self):
            return []

        def fetchone(self):
            return (True,)

    calls = []

    def fake_execute_values(cur, sql, rows):
        calls.append((sql, list(rows)))

    monkeypatch.setattr(load_postgres, "execute_values", fake_execute_values)

    loaded_ids = load_postgres._load_curated_technologies(cur=StubCur())

    assert loaded_ids == {"meta-platforms", "apple-inc"}
    tech_sql, tech_rows = calls[0]
    assert "entity_type" in tech_sql
    assert "tech_relevance_score" in tech_sql
    assert (
        "meta-platforms",
        "meta-platforms",
        "Meta Platforms",
        "Owner of Facebook, Instagram, WhatsApp.",
        "https://about.meta.com/",
        0.85,
        "curated_bootstrap",
        "company",
        0.85,
    ) in tech_rows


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
