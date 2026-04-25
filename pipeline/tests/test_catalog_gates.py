"""Unit tests for QualityOps catalog gates."""

from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from quality import catalog_gates  # noqa: E402


def _write_seeds(seed_dir: Path, technologies: str, aliases: str) -> None:
    seed_dir.mkdir(parents=True, exist_ok=True)
    (seed_dir / "curated_technologies.yaml").write_text(technologies.lstrip())
    (seed_dir / "curated_aliases.yaml").write_text(aliases.lstrip())


def test_catalog_gate_passes_current_repository_seeds(tmp_path):
    failures = catalog_gates.run_catalog_checks(catalog_gates.SEED_DIR)

    report = catalog_gates.write_quality_report(
        suite_name="catalog_gates",
        artifact_name="catalog-gates.json",
        run_id="test-run",
        reports_dir=tmp_path,
        seed_dir=catalog_gates.SEED_DIR,
        failures=failures,
        metrics={"failureCount": len(failures)},
    )

    payload = json.loads(report.read_text())
    assert failures == []
    assert payload["schemaVersion"] == "quality-run/v1"
    assert payload["suites"][0]["status"] == "pass"


def test_catalog_gate_fails_when_alias_canonical_is_missing(tmp_path):
    _write_seeds(
        tmp_path,
        """
        technologies:
          - canonical_name: "Kubernetes"
            entity_type: tool
        """,
        """
        aliases:
          - canonical: "Kubernetes"
            aliases: ["k8s"]
          - canonical: "Grafana"
            aliases: ["grafana"]
        """,
    )

    failures = catalog_gates.run_catalog_checks(tmp_path)

    assert [failure.check for failure in failures] == [
        "curated_aliases_canonical_coverage"
    ]
    assert failures[0].row_ids == ["Grafana"]


def test_catalog_gate_fails_when_seed_row_has_no_label(tmp_path):
    _write_seeds(
        tmp_path,
        """
        technologies:
          - id: "uuid-like-row"
            entity_type: tool
        """,
        "aliases: []\n",
    )

    failures = catalog_gates.run_catalog_checks(tmp_path)

    assert failures[0].check == "catalog_rows_have_labels"
    assert failures[0].row_ids == ["uuid-like-row"]


def test_catalog_gate_fails_ball_class_pattern_for_positive_types(tmp_path):
    _write_seeds(
        tmp_path,
        """
        technologies:
          - canonical_name: "BALL"
            entity_type: programming_language
            tech_relevance_score: 0.65
            quality_score: 0.59
          - canonical_name: "With"
            entity_type: unknown
            tech_relevance_score: 0.65
            quality_score: 0.4
        """,
        "aliases: []\n",
    )

    failures = catalog_gates.run_catalog_checks(tmp_path)

    assert failures[0].check == "no_ball_class_positive_low_quality"
    assert failures[0].row_ids == ["BALL"]


def test_index_gate_fails_when_display_name_is_not_searchable(tmp_path, monkeypatch):
    _write_seeds(
        tmp_path,
        """
        technologies:
          - canonical_name: "Kubernetes"
            entity_type: tool
          - canonical_name: "Grafana"
            entity_type: tool
        """,
        """
        aliases:
          - canonical: "Kubernetes"
            aliases: ["k8s"]
          - canonical: "Grafana"
            aliases: ["grafana"]
        """,
    )

    def fake_search(meili_url, index_name, api_key, query, timeout):
        del meili_url, index_name, api_key, timeout
        if query == "Kubernetes":
            return [{"id": "kubernetes", "name": "Kubernetes"}]
        return []

    monkeypatch.setattr(catalog_gates, "_search_meili", fake_search)

    failures = catalog_gates.run_index_checks(
        tmp_path,
        meili_url="http://meili",
        meili_key="",
        index_name="technologies",
        timeout=0.1,
    )

    assert failures[0].check == "curated_canonicals_searchable_by_display_name"
    assert failures[0].row_ids == ["Grafana"]


def test_index_gate_accepts_separator_variants_in_search_hits(tmp_path, monkeypatch):
    _write_seeds(
        tmp_path,
        """
        technologies:
          - canonical_name: "Argo CD"
            entity_type: tool
        """,
        """
        aliases:
          - canonical: "Argo CD"
            aliases: ["argocd", "argo-cd"]
        """,
    )

    def fake_search(meili_url, index_name, api_key, query, timeout):
        del meili_url, index_name, api_key, query, timeout
        return [{"id": "argo-cd", "name": "argo-cd"}]

    monkeypatch.setattr(catalog_gates, "_search_meili", fake_search)

    failures = catalog_gates.run_index_checks(
        tmp_path,
        meili_url="http://meili",
        meili_key="",
        index_name="technologies",
        timeout=0.1,
    )

    assert failures == []
