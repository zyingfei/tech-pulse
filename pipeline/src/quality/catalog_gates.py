#!/usr/bin/env python3
"""QualityOps data and Meilisearch index gates."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import yaml


ROOT = Path(__file__).resolve().parents[3]
SEED_DIR = ROOT / "data" / "seeds"
REPORTS_DIR = ROOT / "quality" / "reports"
POSITIVE_ENTITY_TYPES = {
    "company",
    "database",
    "framework",
    "library",
    "programming_language",
    "service",
    "tool",
}
SEARCH_LABEL_SEPARATOR_RE = re.compile(r"[^a-z0-9+#]+")


@dataclass(frozen=True)
class GateFailure:
    check: str
    message: str
    row_ids: list[str]

    def as_regression(self) -> dict[str, Any]:
        return {
            "check": self.check,
            "message": self.message,
            "rowIds": self.row_ids,
        }


def _read_yaml(path: Path) -> dict[str, Any]:
    return yaml.safe_load(path.read_text()) or {}


def _seed_paths(seed_dir: Path) -> tuple[Path, Path]:
    return seed_dir / "curated_technologies.yaml", seed_dir / "curated_aliases.yaml"


def _technology_entries(seed_dir: Path) -> list[dict[str, Any]]:
    technologies_path, _ = _seed_paths(seed_dir)
    return list((_read_yaml(technologies_path).get("technologies") or []))


def _alias_entries(seed_dir: Path) -> list[dict[str, Any]]:
    _, aliases_path = _seed_paths(seed_dir)
    return list((_read_yaml(aliases_path).get("aliases") or []))


def _row_id(prefix: str, index: int, value: object | None) -> str:
    text = str(value or "").strip()
    return text or f"{prefix}[{index}]"


def _float_value(value: object | None) -> float | None:
    if value is None:
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _normalized_search_label(value: object | None) -> str:
    text = str(value or "").strip().casefold()
    return SEARCH_LABEL_SEPARATOR_RE.sub("", text)


def _catalog_alias_canonical_failures(seed_dir: Path) -> list[GateFailure]:
    technologies = _technology_entries(seed_dir)
    aliases = _alias_entries(seed_dir)
    technology_canonicals = {
        str(entry.get("canonical_name") or "").strip() for entry in technologies
    }
    technology_canonicals.discard("")

    missing = sorted(
        {
            str(entry.get("canonical") or "").strip()
            for entry in aliases
            if str(entry.get("canonical") or "").strip()
        }
        - technology_canonicals
    )
    if not missing:
        return []
    return [
        GateFailure(
            check="curated_aliases_canonical_coverage",
            message=(
                "curated_aliases.yaml canonical values must exist in "
                "curated_technologies.yaml"
            ),
            row_ids=missing,
        )
    ]


def _seed_label_failures(seed_dir: Path) -> list[GateFailure]:
    missing: list[str] = []
    for index, entry in enumerate(_technology_entries(seed_dir)):
        canonical = str(entry.get("canonical_name") or "").strip()
        name = str(entry.get("name") or "").strip()
        if not canonical and not name:
            missing.append(_row_id("curated_technologies", index, entry.get("id")))

    if not missing:
        return []
    return [
        GateFailure(
            check="catalog_rows_have_labels",
            message="catalog rows must have a non-empty canonical_name or name",
            row_ids=missing,
        )
    ]


def _ball_pattern_failures(seed_dir: Path) -> list[GateFailure]:
    matches: list[str] = []
    for index, entry in enumerate(_technology_entries(seed_dir)):
        entity_type = str(entry.get("entity_type") or "").strip().lower()
        tech_relevance = _float_value(entry.get("tech_relevance_score"))
        quality = _float_value(entry.get("quality_score"))
        if (
            entity_type in POSITIVE_ENTITY_TYPES
            and tech_relevance == 0.65
            and quality is not None
            and quality < 0.6
        ):
            matches.append(
                _row_id("curated_technologies", index, entry.get("canonical_name"))
            )

    if not matches:
        return []
    return [
        GateFailure(
            check="no_ball_class_positive_low_quality",
            message=(
                "positive entity rows must not have tech_relevance_score=0.65 "
                "and quality_score<0.6"
            ),
            row_ids=matches,
        )
    ]


def run_catalog_checks(seed_dir: Path) -> list[GateFailure]:
    return [
        *_catalog_alias_canonical_failures(seed_dir),
        *_seed_label_failures(seed_dir),
        *_ball_pattern_failures(seed_dir),
    ]


def _post_json(url: str, payload: dict[str, Any], api_key: str, timeout: float) -> Any:
    data = json.dumps(payload).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=data,
        headers={
            "Content-Type": "application/json",
            **({"Authorization": f"Bearer {api_key}"} if api_key else {}),
        },
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:  # noqa: S310
        return json.loads(response.read().decode("utf-8"))


def _search_meili(
    meili_url: str, index_name: str, api_key: str, query: str, timeout: float
) -> list[dict[str, Any]]:
    base_url = meili_url.rstrip("/")
    response = _post_json(
        f"{base_url}/indexes/{index_name}/search",
        {
            "q": query,
            "limit": 5,
            "attributesToRetrieve": ["id", "name", "canonical_name", "aliases"],
        },
        api_key,
        timeout,
    )
    return list(response.get("hits") or [])


def run_index_checks(
    seed_dir: Path,
    meili_url: str,
    meili_key: str,
    index_name: str,
    timeout: float,
) -> list[GateFailure]:
    failures = list(_catalog_alias_canonical_failures(seed_dir))
    if failures:
        return failures

    missing: list[str] = []
    unreachable: str | None = None
    for entry in _technology_entries(seed_dir):
        display_name = str(entry.get("canonical_name") or entry.get("name") or "").strip()
        if not display_name:
            continue
        try:
            hits = _search_meili(meili_url, index_name, meili_key, display_name, timeout)
        except (OSError, TimeoutError, urllib.error.URLError, urllib.error.HTTPError) as exc:
            unreachable = str(exc)
            break
        normalized_display_name = _normalized_search_label(display_name)
        matched = any(
            _normalized_search_label(hit.get("name"))
            == normalized_display_name
            or _normalized_search_label(hit.get("canonical_name"))
            == normalized_display_name
            for hit in hits
        )
        if not matched:
            missing.append(display_name)

    if unreachable:
        failures.append(
            GateFailure(
                check="meilisearch_reachable",
                message=f"Meilisearch index '{index_name}' is not reachable: {unreachable}",
                row_ids=[meili_url],
            )
        )
    if missing:
        failures.append(
            GateFailure(
                check="curated_canonicals_searchable_by_display_name",
                message=(
                    "every curated_technologies.yaml canonical must be searchable "
                    "in Meilisearch by display name"
                ),
                row_ids=missing,
            )
        )
    return failures


def _git_ref(args: list[str], fallback: str) -> str:
    try:
        return subprocess.check_output(  # noqa: S603
            ["git", *args],
            cwd=ROOT,
            text=True,
            stderr=subprocess.DEVNULL,
        ).strip() or fallback
    except Exception:  # noqa: BLE001
        return fallback


def _default_run_id() -> str:
    stamp = datetime.now(UTC).strftime("%Y-%m-%dT%H-%M-%SZ")
    short_sha = _git_ref(["rev-parse", "--short", "HEAD"], "unknown")
    return f"{stamp}_{short_sha}"


def _file_sha(path: Path) -> str:
    if not path.exists():
        return "missing"
    return hashlib.sha256(path.read_bytes()).hexdigest()


def write_quality_report(
    *,
    suite_name: str,
    artifact_name: str,
    run_id: str,
    reports_dir: Path,
    seed_dir: Path,
    failures: list[GateFailure],
    metrics: dict[str, Any],
    meili_index_name: str | None = None,
) -> Path:
    run_dir = reports_dir / run_id
    run_dir.mkdir(parents=True, exist_ok=True)
    artifact_path = run_dir / artifact_name
    technologies_path, aliases_path = _seed_paths(seed_dir)
    status = "fail" if failures else "pass"
    report = {
        "schemaVersion": "quality-run/v1",
        "runId": run_id,
        "baselineRef": os.getenv("QUALITY_BASELINE_REF", "main"),
        "candidateRef": os.getenv(
            "QUALITY_CANDIDATE_REF", _git_ref(["rev-parse", "--abbrev-ref", "HEAD"], "HEAD")
        ),
        "artifactVersions": {
            "catalog": {
                "curatedTechnologiesSha256": _file_sha(technologies_path),
                "curatedAliasesSha256": _file_sha(aliases_path),
            },
            "meiliIndex": meili_index_name or os.getenv("MEILI_INDEX_NAME", "technologies"),
            "gatewayImage": os.getenv("GATEWAY_IMAGE_DIGEST", ""),
            "extensionBuild": os.getenv("EXTENSION_BUILD_VERSION", ""),
        },
        "suites": [
            {
                "name": suite_name,
                "status": status,
                "metrics": metrics,
                "regressions": [failure.as_regression() for failure in failures],
                "artifacts": [str(artifact_path.relative_to(run_dir))],
            }
        ],
        "decision": {
            "verdict": "reject" if failures else "promote",
            "reasons": [failure.message for failure in failures],
        },
    }
    artifact_path.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
    return artifact_path


def _catalog_metrics(seed_dir: Path, failures: list[GateFailure]) -> dict[str, Any]:
    return {
        "curatedTechnologyRows": len(_technology_entries(seed_dir)),
        "curatedAliasRows": len(_alias_entries(seed_dir)),
        "failureCount": len(failures),
    }


def _index_metrics(seed_dir: Path, failures: list[GateFailure]) -> dict[str, Any]:
    return {
        "curatedTechnologyRows": len(_technology_entries(seed_dir)),
        "failureCount": len(failures),
    }


def _add_common_args(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--seed-dir", type=Path, default=SEED_DIR)
    parser.add_argument("--run-id", default=os.getenv("QUALITY_RUN_ID") or _default_run_id())
    parser.add_argument("--reports-dir", type=Path, default=REPORTS_DIR)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Run QualityOps data gates")
    subparsers = parser.add_subparsers(dest="suite")

    catalog = subparsers.add_parser("catalog", help="Run catalog seed quality gates")
    _add_common_args(catalog)

    index = subparsers.add_parser("index", help="Run Meilisearch index quality gates")
    _add_common_args(index)
    index.add_argument("--meili-url", default=os.getenv("MEILI_URL", "http://localhost:7700"))
    index.add_argument("--meili-key", default=os.getenv("MEILI_MASTER_KEY", ""))
    index.add_argument("--index-name", default=os.getenv("MEILI_INDEX_NAME", "technologies"))
    index.add_argument("--timeout", type=float, default=5.0)

    args = parser.parse_args(argv)
    if not args.suite:
        parser.error("suite is required")

    if args.suite == "catalog":
        failures = run_catalog_checks(args.seed_dir)
        artifact_path = write_quality_report(
            suite_name="catalog_gates",
            artifact_name="catalog-gates.json",
            run_id=args.run_id,
            reports_dir=args.reports_dir,
            seed_dir=args.seed_dir,
            failures=failures,
            metrics=_catalog_metrics(args.seed_dir, failures),
        )
    else:
        failures = run_index_checks(
            args.seed_dir,
            args.meili_url,
            args.meili_key,
            args.index_name,
            args.timeout,
        )
        artifact_path = write_quality_report(
            suite_name="index_gates",
            artifact_name="index-gates.json",
            run_id=args.run_id,
            reports_dir=args.reports_dir,
            seed_dir=args.seed_dir,
            failures=failures,
            metrics=_index_metrics(args.seed_dir, failures),
            meili_index_name=args.index_name,
        )

    print(f"[quality] wrote {artifact_path}")
    for failure in failures:
        print(
            f"[quality] FAIL {failure.check}: {failure.message}; "
            f"rowIds={failure.row_ids[:20]}",
            file=sys.stderr,
        )
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
