"""Unit tests for entity_type derivation in enrich_alias_metadata.py."""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import enrich_alias_metadata as eam  # noqa: E402


def _entity(**overrides) -> eam.EntityFeatureRow:
    base = {
        "entity_id": "example",
        "canonical_name": "Example",
        "name": "Example",
        "source": "",
        "category_id": "",
        "current_entity_type": "unknown",
        "alias_kinds": frozenset(),
    }
    base.update(overrides)
    return eam.EntityFeatureRow(**base)


def test_package_alias_derives_library_type():
    update = eam.derive_entity_features(
        _entity(alias_kinds=frozenset({"canonical", "package"})),
        curated_entity_types={},
    )

    assert update.entity_type == "library"
    assert update.tech_relevance_score == 0.75


def test_repo_only_derives_tool_type():
    update = eam.derive_entity_features(
        _entity(alias_kinds=frozenset({"canonical", "repo"})),
        curated_entity_types={},
    )

    assert update.entity_type == "tool"
    assert update.tech_relevance_score == 0.65


def test_curated_entity_reads_type_from_seed_map():
    update = eam.derive_entity_features(
        _entity(
            entity_id="meta-platforms",
            canonical_name="Meta Platforms",
            name="Meta Platforms",
            source="curated_bootstrap",
        ),
        curated_entity_types={"meta-platforms": "company"},
    )

    assert update.entity_type == "company"
    assert update.tech_relevance_score == 0.85


def test_unknown_default_stays_unknown_with_default_relevance():
    update = eam.derive_entity_features(
        _entity(alias_kinds=frozenset({"canonical"})),
        curated_entity_types={},
    )

    assert update.entity_type == "unknown"
    assert update.tech_relevance_score == 0.5


def test_wikidata_language_category_derives_programming_language():
    update = eam.derive_entity_features(
        _entity(category_id="languages"),
        curated_entity_types={},
    )

    assert update.entity_type == "programming_language"
    assert update.tech_relevance_score == 0.5


def test_wikidata_framework_type_is_preserved():
    update = eam.derive_entity_features(
        _entity(current_entity_type="framework"),
        curated_entity_types={},
    )

    assert update.entity_type == "framework"
