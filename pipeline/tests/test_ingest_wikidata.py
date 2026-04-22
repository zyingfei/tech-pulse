"""Unit tests for ingest_wikidata.py.

Covers query builder, category health, and alias batching — all without
touching the Wikidata endpoint.
"""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import ingest_wikidata as iw


class TestCategoryAllowlist:
    def test_all_categories_have_known_modes(self):
        valid = {"class_root", "has_use"}
        for c in iw.CATEGORIES:
            assert c.mode in valid, f"{c.qid} has unknown mode {c.mode!r}"

    def test_no_duplicate_qids(self):
        qids = [c.qid for c in iw.CATEGORIES]
        assert len(qids) == len(set(qids)), "duplicate QIDs in CATEGORIES"

    def test_class_root_and_has_use_both_populated(self):
        """Both modes should carry real entries so the two-mode logic is exercised."""
        class_root = [c for c in iw.CATEGORIES if c.mode == "class_root"]
        has_use = [c for c in iw.CATEGORIES if c.mode == "has_use"]
        assert len(class_root) >= 5
        assert len(has_use) >= 1

    def test_expected_labels_nonempty(self):
        for c in iw.CATEGORIES:
            assert c.expected_label.strip(), f"{c.qid} has blank expected_label"


class TestBuildCategoryQuery:
    def test_class_root_uses_p31_closure(self):
        c = iw.Category("Q9143", "language", "programming language", "class_root")
        q = iw.build_category_query(c, limit=100)
        assert "wdt:P31/wdt:P279*" in q
        assert "wd:Q9143" in q
        assert "LIMIT 100" in q

    def test_class_root_has_union_driver_not_filter_exists(self):
        """The critical speed fix — UNION triple-pattern instead of FILTER(EXISTS)."""
        c = iw.Category("Q9143", "language", "programming language", "class_root")
        q = iw.build_category_query(c, limit=100)
        assert "UNION" in q
        assert "wdt:P277" in q
        assert "wdt:P178" in q
        assert "wdt:P1324" in q
        assert "FILTER(EXISTS" not in q

    def test_has_use_uses_p366(self):
        c = iw.Category("Q2727468", "devops", "build automation", "has_use")
        q = iw.build_category_query(c, limit=100)
        assert "wdt:P366" in q
        assert "wd:Q2727468" in q

    def test_has_use_constrains_to_software_class(self):
        c = iw.Category("Q2727468", "devops", "build automation", "has_use")
        q = iw.build_category_query(c, limit=100)
        assert "Q7397" in q  # software
        assert "Q341" in q   # free software
        assert "Q1130645" in q  # open-source software

    def test_unknown_mode_raises(self):
        c = iw.Category("Q1", "bogus", "bogus", "unknown_mode")
        with pytest.raises(ValueError, match="Unknown query mode"):
            iw.build_category_query(c, limit=100)


class TestFetchCategoryHealth:
    def test_empty_result_reports_empty_status(self, monkeypatch):
        category = iw.Category("Q9143", "language", "programming language", "class_root")
        monkeypatch.setattr(iw, "lookup_label", lambda qid: "programming language")
        monkeypatch.setattr(iw, "_sparql", lambda q: [])
        rows, health = iw.fetch_category(category, limit=100)
        assert rows == []
        assert health["status"] == "empty"
        assert health["qid"] == "Q9143"
        assert health["rows_returned"] == 0

    def test_qid_with_wrong_label_is_flagged(self, monkeypatch):
        category = iw.Category("Q28539", "infrastructure", "web server", "class_root")
        # Reality: Q28539 is 'Karrharde', not 'web server'
        monkeypatch.setattr(iw, "lookup_label", lambda qid: "Karrharde")
        called = []
        monkeypatch.setattr(iw, "_sparql", lambda q: called.append(q) or [])
        rows, health = iw.fetch_category(category, limit=100)
        assert rows == []
        assert health["status"] == "qid_mismatch"
        assert "Karrharde" in health["note"]
        # The main query should NOT have been executed — we skip early
        assert called == []

    def test_qid_missing_label_is_flagged(self, monkeypatch):
        category = iw.Category("Q999999999", "devops", "nonexistent", "class_root")
        monkeypatch.setattr(iw, "lookup_label", lambda qid: None)
        rows, health = iw.fetch_category(category, limit=100)
        assert rows == []
        assert health["status"] == "qid_mismatch"
        assert health["actual_label"] is None

    def test_truncation_flagged_when_at_limit(self, monkeypatch):
        category = iw.Category("Q9143", "language", "programming language", "class_root")
        monkeypatch.setattr(iw, "lookup_label", lambda qid: "programming language")
        # Return exactly 'limit' bindings
        bindings = [
            {"item": {"value": f"http://www.wikidata.org/entity/Q{i}"}, "itemLabel": {"value": f"lang{i}"}}
            for i in range(5)
        ]
        monkeypatch.setattr(iw, "_sparql", lambda q: bindings)
        rows, health = iw.fetch_category(category, limit=5)
        assert len(rows) == 5
        assert health["status"] == "truncated"

    def test_query_error_flagged(self, monkeypatch):
        category = iw.Category("Q9143", "language", "programming language", "class_root")
        monkeypatch.setattr(iw, "lookup_label", lambda qid: "programming language")

        def _boom(query):
            raise RuntimeError("timeout")

        monkeypatch.setattr(iw, "_sparql", _boom)
        rows, health = iw.fetch_category(category, limit=100)
        assert rows == []
        assert health["status"] == "query_error"
        assert "timeout" in health["note"]

    def test_successful_query_returns_rows_with_type(self, monkeypatch):
        category = iw.Category("Q9143", "language", "programming language", "class_root")
        monkeypatch.setattr(iw, "lookup_label", lambda qid: "programming language")
        bindings = [
            {
                "item": {"value": "http://www.wikidata.org/entity/Q28865"},
                "itemLabel": {"value": "Python"},
                "itemDescription": {"value": "programming language"},
            },
            {
                "item": {"value": "http://www.wikidata.org/entity/Q251"},
                "itemLabel": {"value": "Java"},
            },
        ]
        monkeypatch.setattr(iw, "_sparql", lambda q: bindings)
        rows, health = iw.fetch_category(category, limit=100)
        assert len(rows) == 2
        assert all(r["type"] == "language" for r in rows)
        assert health["status"] == "ok"


class TestHealthReport:
    def test_summarise_counts_by_status(self):
        records = [
            {"status": "ok", "rows_returned": 100},
            {"status": "ok", "rows_returned": 50},
            {"status": "empty", "rows_returned": 0},
            {"status": "qid_mismatch", "rows_returned": 0},
        ]
        summary = iw.summarise_health(records)
        assert summary["total_categories"] == 4
        assert summary["total_rows"] == 150
        assert summary["status_counts"] == {"ok": 2, "empty": 1, "qid_mismatch": 1}

    def test_write_health_report_persists_json(self, tmp_path):
        records = [
            {
                "qid": "Q9143",
                "expected_label": "programming language",
                "actual_label": "programming language",
                "query_mode": "class_root",
                "rows_returned": 100,
                "status": "ok",
                "note": "",
            }
        ]
        path = tmp_path / "health.json"
        iw.write_health_report(records, path)
        assert path.exists()

        import json
        loaded = json.loads(path.read_text())
        assert loaded["total_categories"] == 1
        assert loaded["total_rows"] == 100
        assert loaded["categories"][0]["qid"] == "Q9143"


class TestCheckpointing:
    def test_save_then_load_roundtrip(self, tmp_path, monkeypatch):
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        rows = [
            {"wd_id": "Q1", "display_name": "A", "description": "", "type": "language"},
            {"wd_id": "Q2", "display_name": "B", "description": "", "type": "language"},
        ]
        iw.save_checkpoint("Q9143", 5000, rows)
        loaded = iw.load_checkpoint("Q9143", 5000)
        assert loaded is not None
        assert {r["wd_id"] for r in loaded} == {"Q1", "Q2"}

    def test_load_returns_none_when_missing(self, tmp_path, monkeypatch):
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        assert iw.load_checkpoint("Q9143", 5000) is None

    def test_empty_checkpoint_remembered_as_empty(self, tmp_path, monkeypatch):
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        iw.save_checkpoint("Q9143", 5000, [])
        loaded = iw.load_checkpoint("Q9143", 5000)
        assert loaded == []

    def test_limit_and_schema_version_in_filename(self, tmp_path, monkeypatch):
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        monkeypatch.setattr(iw, "CHECKPOINT_SCHEMA_VERSION", "v2")
        iw.save_checkpoint(
            "Q9143",
            5000,
            [{"wd_id": "Q1", "display_name": "x", "description": "", "type": "t"}],
        )
        assert (tmp_path / "Q9143__v2_L5000.parquet").exists()

    def test_smaller_limit_reuses_wider_checkpoint(self, tmp_path, monkeypatch):
        """If a 50000-row checkpoint exists, a 5000-row request can reuse it."""
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        rows = [
            {"wd_id": f"Q{i}", "display_name": f"x{i}", "description": "", "type": "t"}
            for i in range(10)
        ]
        iw.save_checkpoint("Q9143", 50000, rows)
        loaded = iw.load_checkpoint("Q9143", 5000)
        assert loaded is not None
        assert len(loaded) == 10

    def test_wider_limit_does_NOT_reuse_narrow_checkpoint(self, tmp_path, monkeypatch):
        """A small-limit checkpoint must not mask a larger ask."""
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        iw.save_checkpoint(
            "Q9143",
            5000,
            [{"wd_id": "Q1", "display_name": "x", "description": "", "type": "t"}],
        )
        assert iw.load_checkpoint("Q9143", 50000) is None

    def test_fetch_with_checkpoint_short_circuits(self, tmp_path, monkeypatch):
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        monkeypatch.delenv("PIPELINE_FORCE", raising=False)
        category = iw.Category("Q9143", "language", "programming language", "class_root")
        iw.save_checkpoint(
            "Q9143",
            100,
            [{"wd_id": "Q1", "display_name": "A", "description": "", "type": "language"}],
        )

        called = []
        monkeypatch.setattr(iw, "_sparql", lambda q: called.append(q) or [])
        monkeypatch.setattr(iw, "lookup_label", lambda q: called.append("label") or "programming language")

        rows, health = iw.fetch_category_with_checkpoint(category, limit=100)
        assert len(rows) == 1
        assert health["status"] == "checkpoint"
        assert called == [], "SPARQL should not be called when checkpoint exists"

    def test_pipeline_force_bypasses_checkpoint(self, tmp_path, monkeypatch):
        """PIPELINE_FORCE=1 must ignore any existing checkpoint and re-fetch."""
        monkeypatch.setattr(iw, "CHECKPOINT_DIR", tmp_path)
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        category = iw.Category("Q9143", "language", "programming language", "class_root")
        iw.save_checkpoint(
            "Q9143",
            100,
            [{"wd_id": "QOLD", "display_name": "old", "description": "", "type": "language"}],
        )

        # Pretend SPARQL returns a fresh row
        monkeypatch.setattr(iw, "lookup_label", lambda q: "programming language")
        monkeypatch.setattr(
            iw,
            "_sparql",
            lambda q: [
                {
                    "item": {"value": "http://www.wikidata.org/entity/QNEW"},
                    "itemLabel": {"value": "new"},
                }
            ],
        )

        rows, health = iw.fetch_category_with_checkpoint(category, limit=100)
        assert len(rows) == 1
        assert rows[0]["wd_id"] == "QNEW"
        assert health["status"] == "ok"


class TestFetchAliases:
    def test_batch_size_default_is_1000(self, monkeypatch):
        """The 200 -> 1000 bump is the second speed fix — regress-guard it."""
        calls = []
        monkeypatch.setattr(iw, "_sparql", lambda q: calls.append(q) or [])
        iw.fetch_aliases([f"Q{i}" for i in range(2500)])
        # 2500 / 1000 = 3 batches
        assert len(calls) == 3

    def test_explicit_batch_size_respected(self, monkeypatch):
        calls = []
        monkeypatch.setattr(iw, "_sparql", lambda q: calls.append(q) or [])
        iw.fetch_aliases([f"Q{i}" for i in range(500)], batch_size=100)
        assert len(calls) == 5

    def test_batch_failure_does_not_abort_others(self, monkeypatch):
        call_count = [0]

        def _sparql_flaky(query):
            call_count[0] += 1
            if call_count[0] == 1:
                raise RuntimeError("flaky")
            return []

        monkeypatch.setattr(iw, "_sparql", _sparql_flaky)
        # 3 batches; first one raises — function should keep going
        result = iw.fetch_aliases([f"Q{i}" for i in range(2500)])
        assert call_count[0] == 3
        assert result == {}


class TestAliasQueryUnionP1449:
    """B1: the alias SPARQL now UNION-fetches skos:altLabel AND wdt:P1449.

    We don't hit the network — we assert the query template itself contains
    both properties and the binding-parser demux correctly attributes each
    alias to its bucket.
    """

    def test_alias_query_contains_both_properties(self):
        # Template substitution with a single placeholder item.
        rendered = iw.ALIAS_QUERY.format(items="wd:Q28865")
        assert "skos:altLabel" in rendered, "altLabel arm missing from UNION"
        assert "wdt:P1449" in rendered, "P1449 arm missing from UNION"
        assert "UNION" in rendered, "altLabel and P1449 must be UNION-joined"
        # English-only filter applies to BOTH arms — we don't want Japanese
        # nicknames leaking into the English-only aliases bucket.
        assert rendered.count('LANG(?') >= 2

    def test_fetch_aliases_demuxes_altlabel_and_nickname(self, monkeypatch):
        """SPARQL returns aliases/altlabels/nicknames per item; fetch_aliases
        should keep the three buckets separate for downstream attribution."""
        # Simulate the shape the real SPARQL engine returns with GROUP_CONCAT.
        bindings = [
            {
                "item": {"value": "http://www.wikidata.org/entity/Q28865"},
                "aliases": {"value": "Py|python3"},
                "altlabels": {"value": "Py"},
                "nicknames": {"value": "python3"},
            },
            {
                "item": {"value": "http://www.wikidata.org/entity/Q251"},
                "aliases": {"value": "JVM lang"},
                "altlabels": {"value": "JVM lang"},
                "nicknames": {"value": ""},
            },
        ]
        monkeypatch.setattr(iw, "_sparql", lambda q: bindings)
        result = iw.fetch_aliases(["Q28865", "Q251"])
        assert set(result) == {"Q28865", "Q251"}
        assert result["Q28865"]["aliases"] == "Py|python3"
        assert result["Q28865"]["altlabels"] == "Py"
        assert result["Q28865"]["nicknames"] == "python3"
        # Q251 has no nickname — bucket is empty string, not missing.
        assert result["Q251"]["nicknames"] == ""

    def test_fetch_aliases_skips_rows_with_all_buckets_empty(self, monkeypatch):
        """An OPTIONAL-only match on a Wikidata item with neither altLabel
        nor P1449 should NOT create a wd_id entry (was: previously it would
        add `aliases=""` which downstream code had to skip)."""
        bindings = [
            {
                "item": {"value": "http://www.wikidata.org/entity/Q1"},
                "aliases": {"value": ""},
                "altlabels": {"value": ""},
                "nicknames": {"value": ""},
            }
        ]
        monkeypatch.setattr(iw, "_sparql", lambda q: bindings)
        result = iw.fetch_aliases(["Q1"])
        assert result == {}
