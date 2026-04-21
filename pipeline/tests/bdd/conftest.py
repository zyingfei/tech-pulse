"""pytest-bdd wiring for pipeline BDD suite.

Scenarios live under tests/bdd/features/*.feature. Step definitions live in
tests/bdd/step_defs/*.py. The `src` path is prepended here so step modules can
import `prefect_pipeline` directly.
"""

from __future__ import annotations

import sys
from pathlib import Path

PIPELINE_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(PIPELINE_ROOT / "src"))
