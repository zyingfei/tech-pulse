"""Unit tests for resolve_entities.should_merge_pair and build_record.

Focus: the short-name guard. Prior to this PR, two records whose names both
normalised to "rx" (GNU rx tool + ReactiveX alias) auto-merged via the exact-
match gate.  These tests lock the fix so the regression can't come back.
"""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from resolve_entities import build_record, should_merge_pair  # noqa: E402

PHANTOM_LABELS = (
    "Build",
    "CLI",
    "Compose",
    "Control",
    "File",
    "From",
    "Google",
    "Has",
    "Make",
    "Open",
    "Self",
    "Time",
    "WEB",
    "With",
)

TRUSTED_SOURCES = ("curated", "wikidata", "depsdev")
UNTRUSTED_SOURCES = ("github", "survey")
SAFE_KEEPERS = ("Docker", "Kubernetes", "Python", "PyTorch", "FastAPI")


def _pair(
    name_l: str,
    name_r: str,
    probability: float = 0.5,
    variants_l: list[str] | None = None,
    variants_r: list[str] | None = None,
) -> dict:
    return {
        "normalized_name_l": name_l,
        "normalized_name_r": name_r,
        "match_probability": probability,
        "name_variants_l": variants_l or [name_l],
        "name_variants_r": variants_r or [name_r],
    }


def _record(label: str, source: str) -> dict[str, object] | None:
    return build_record(
        source=source,
        source_entity_id=f"{source}:{label.lower()}",
        raw_name=label,
        display_name=label,
    )


class TestShortNameGuard:
    def test_short_name_exact_match_blocked_at_low_probability(self):
        """'rx' == 'rx' with probability=0.5 must NOT merge (was auto-merging)."""
        merge, reason, _ = should_merge_pair(_pair("rx", "rx", probability=0.5))
        assert merge is False
        assert reason == "short_name_guard"

    def test_short_name_exact_match_allowed_at_high_evidence(self):
        """'rx' == 'rx' with high probability AND high rapidfuzz still merges."""
        merge, reason, _ = should_merge_pair(
            _pair(
                "rx",
                "rx",
                probability=0.99,
                variants_l=["rx", "RX"],
                variants_r=["rx", "RX"],
            )
        )
        assert merge is True

    def test_three_char_name_blocked_without_strong_evidence(self):
        """Boundary: min(len)=3 is still guarded."""
        merge, reason, _ = should_merge_pair(_pair("sql", "sql", probability=0.7))
        assert merge is False
        assert reason == "short_name_guard"

    def test_four_char_name_not_subject_to_guard(self):
        """Names of length 4+ use the normal paths — 'java' == 'java' merges."""
        merge, reason, _ = should_merge_pair(_pair("java", "java"))
        assert merge is True
        assert reason == "normalized_match"

    def test_long_name_exact_match_always_merges(self):
        """'kubernetes' == 'kubernetes' is unaffected."""
        merge, reason, _ = should_merge_pair(_pair("kubernetes", "kubernetes"))
        assert merge is True
        assert reason == "normalized_match"

    def test_short_name_mismatch_still_blocked(self):
        """'rx' vs 'ry' with low probability returns skip — ensures the
        guard doesn't change the no-match path."""
        merge, reason, _ = should_merge_pair(_pair("rx", "ry", probability=0.3))
        assert merge is False

    def test_empty_normalized_name_falls_through(self):
        """An empty normalized_name on either side should not trigger the guard."""
        merge, _, _ = should_merge_pair(
            _pair("", "foo", probability=0.99, variants_l=["foo"], variants_r=["foo"])
        )
        # With empty left_norm, the guard doesn't apply; high probability wins.
        assert merge is True


class TestNormalProbabilityPaths:
    def test_high_probability_merges_without_name_match(self):
        merge, reason, _ = should_merge_pair(
            _pair(
                "django",
                "djanga",
                probability=0.9,
                variants_l=["django"],
                variants_r=["djanga"],
            )
        )
        assert merge is True
        assert reason == "high_probability"

    def test_low_probability_low_similarity_skips(self):
        merge, reason, _ = should_merge_pair(
            _pair("alpha", "beta", probability=0.2)
        )
        assert merge is False
        assert reason == "skip"


class TestSingleTokenCommonWordGate:
    @pytest.mark.parametrize("label", PHANTOM_LABELS)
    @pytest.mark.parametrize("source", UNTRUSTED_SOURCES)
    def test_common_word_phantoms_without_trusted_provenance_are_rejected(self, label: str, source: str):
        assert _record(label, source) is None

    @pytest.mark.parametrize("label", PHANTOM_LABELS)
    @pytest.mark.parametrize("source", TRUSTED_SOURCES)
    def test_common_word_phantoms_with_trusted_provenance_are_kept(self, label: str, source: str):
        record = _record(label, source)
        assert record is not None
        assert record["source"] == source

    @pytest.mark.parametrize("label", SAFE_KEEPERS)
    @pytest.mark.parametrize("source", UNTRUSTED_SOURCES)
    def test_non_common_word_technologies_still_build_without_trusted_provenance(
        self, label: str, source: str
    ):
        record = _record(label, source)
        assert record is not None
        assert record["source"] == source
