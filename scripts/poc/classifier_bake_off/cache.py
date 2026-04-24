"""Cache environment helpers for local classifier model downloads."""

from __future__ import annotations

import os
from pathlib import Path


def ensure_hf_cache_env() -> None:
    """Default Hugging Face caches under the project cache root when unset."""
    if "HF_HOME" not in os.environ:
        cache_root = os.environ.get("TECHPULSE_CACHE_ROOT")
        if cache_root:
            os.environ["HF_HOME"] = str(Path(cache_root).expanduser() / "huggingface")
        else:
            os.environ["HF_HOME"] = str(Path(".cache") / "huggingface")

    hf_home = Path(os.environ["HF_HOME"]).expanduser()
    os.environ.setdefault("HF_DATASETS_CACHE", str(hf_home / "datasets"))
    os.environ.setdefault("HF_HUB_CACHE", str(hf_home / "hub"))
