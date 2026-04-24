"""Repository invariant for curated alias canonical coverage."""

from __future__ import annotations

from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]
SEED_DIR = ROOT / "data" / "seeds"


def _canonical_values(path: Path, top_level_key: str, field: str) -> set[str]:
    doc = yaml.safe_load(path.read_text()) or {}
    entries = doc.get(top_level_key) or []
    return {
        value
        for entry in entries
        if (value := (entry.get(field) or "").strip())
    }


def test_every_curated_alias_canonical_has_curated_technology_entry():
    technology_canonicals = _canonical_values(
        SEED_DIR / "curated_technologies.yaml",
        "technologies",
        "canonical_name",
    )
    alias_canonicals = _canonical_values(
        SEED_DIR / "curated_aliases.yaml",
        "aliases",
        "canonical",
    )

    missing = sorted(alias_canonicals - technology_canonicals)

    assert not missing, (
        "Every canonical in curated_aliases.yaml must have a matching "
        f"curated_technologies.yaml entry; missing: {missing}"
    )


def test_curated_technologies_seed_has_recall_floor():
    technology_canonicals = _canonical_values(
        SEED_DIR / "curated_technologies.yaml",
        "technologies",
        "canonical_name",
    )

    assert len(technology_canonicals) >= 100
