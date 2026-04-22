"""Unit tests for ingest_hn.py — slice-and-flush partitioned writer."""

from __future__ import annotations

import importlib
import os
import sys
import tempfile
from pathlib import Path
from unittest.mock import patch

import polars as pl

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import ingest_hn  # noqa: E402


def _mk_rows(n: int, start_id: int = 1, start_ts: int = 1_700_000_000) -> list[dict]:
    """Minimal rows matching the julien040 HN schema."""
    return [
        {
            "id": start_id + i,
            "title": f"title-{start_id + i}",
            "url": "http://example.com",
            "score": 10 + i,
            "time": start_ts + i,
            "comments": i,
            "author": "alice",
        }
        for i in range(n)
    ]


def _reload_with_env(**env: str):
    """Reload ingest_hn after setting env so CONFIG picks up the new values."""
    with patch.dict(os.environ, env):
        importlib.reload(ingest_hn)
    return ingest_hn


def _parts(out_dir: Path) -> list[Path]:
    return sorted(out_dir.glob("part-*.parquet"))


class TestIngestHN:
    def test_max_rows_zero_unbounded(self):
        """MAX_ROWS=0 streams everything the generator yields."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            rows = _mk_rows(10)
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="0", HN_CHUNK_SIZE="100"
            )
            with patch("ingest_hn.load_dataset", return_value=iter(rows)):
                assert mod.main() == 0

            parts = _parts(out)
            assert len(parts) == 1, f"expected 1 partition, got {parts}"
            df = pl.read_parquet(parts[0])
            assert len(df) == 10

    def test_max_rows_caps(self):
        """MAX_ROWS=50 stops at 50 rows even though generator has 100."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            rows = _mk_rows(100)
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="50", HN_CHUNK_SIZE="200"
            )
            with patch("ingest_hn.load_dataset", return_value=iter(rows)):
                assert mod.main() == 0

            parts = _parts(out)
            total = sum(len(pl.read_parquet(p)) for p in parts)
            assert total == 50

    def test_chunking(self):
        """CHUNK_SIZE=3 with 7 rows → 3 partitions (3+3+1)."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            rows = _mk_rows(7)
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="0", HN_CHUNK_SIZE="3"
            )
            with patch("ingest_hn.load_dataset", return_value=iter(rows)):
                assert mod.main() == 0

            parts = _parts(out)
            assert len(parts) == 3
            sizes = [len(pl.read_parquet(p)) for p in parts]
            assert sizes == [3, 3, 1]

    def test_empty_dataset(self):
        """Empty generator → directory exists, no partitions, exit 0."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="0", HN_CHUNK_SIZE="3"
            )
            with patch("ingest_hn.load_dataset", return_value=iter([])):
                assert mod.main() == 0

            assert out.exists() and out.is_dir()
            assert _parts(out) == []

    def test_cleans_prior_partitions(self):
        """Stale partition from a previous run gets wiped before new write."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            out.mkdir(parents=True)
            # Pre-seed a stale part-9999 that a new run should delete.
            stale_df = pl.DataFrame({"junk": [1, 2, 3]})
            stale_path = out / "part-9999.parquet"
            stale_df.write_parquet(stale_path)
            assert stale_path.exists()

            rows = _mk_rows(5)
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="0", HN_CHUNK_SIZE="10"
            )
            with patch("ingest_hn.load_dataset", return_value=iter(rows)):
                assert mod.main() == 0

            parts = _parts(out)
            assert [p.name for p in parts] == ["part-0000.parquet"]
            assert not stale_path.exists()

    def test_legacy_single_file_layout_is_replaced(self):
        """Prior single-file output gets removed so a new directory can take its place."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            # Simulate legacy single-file layout
            legacy_df = pl.DataFrame({"whatever": [1]})
            out.parent.mkdir(parents=True, exist_ok=True)
            legacy_df.write_parquet(out)
            assert out.is_file()

            rows = _mk_rows(2)
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="0", HN_CHUNK_SIZE="10"
            )
            with patch("ingest_hn.load_dataset", return_value=iter(rows)):
                assert mod.main() == 0

            assert out.is_dir()
            parts = _parts(out)
            assert [p.name for p in parts] == ["part-0000.parquet"]

    def test_output_schema_is_canonical(self):
        """Projection to canonical columns + date-from-epoch."""
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "discussion_signals.parquet"
            rows = _mk_rows(3)
            mod = _reload_with_env(
                OUTPUT_PATH=str(out), MAX_ROWS="0", HN_CHUNK_SIZE="10"
            )
            with patch("ingest_hn.load_dataset", return_value=iter(rows)):
                assert mod.main() == 0

            parts = _parts(out)
            df = pl.read_parquet(parts[0])
            assert set(df.columns) == {"id", "title", "score", "timestamp", "comment_count", "date"}
            # `date` must be a real Date column (derived from epoch).
            assert df.schema["date"] == pl.Date
