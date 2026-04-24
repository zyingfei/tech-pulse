from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from classifier.constants import NO_ENTITY_ID, UNKNOWN_TECH_ENTITY_ID  # noqa: E402


def test_classifier_sentinel_entity_ids_are_importable():
    assert NO_ENTITY_ID == "__no_entity__"
    assert UNKNOWN_TECH_ENTITY_ID == "__unknown_tech__"
