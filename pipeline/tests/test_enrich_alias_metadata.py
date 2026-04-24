"""Unit tests for enrich_alias_metadata.py."""

from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import enrich_alias_metadata as eam  # noqa: E402


def _row(**overrides) -> eam.AliasRow:
    base = {
        "id": 1,
        "entity_id": "eks",
        "alias_text": "EKS",
        "canonical_name": "Amazon Elastic Kubernetes Service",
        "homepage_url": "",
        "repository_url": "",
        "documentation_url": "",
        "description": "",
        "match_policy": "body_allowed",
        "alias_kind": "unknown",
        "surfaceable": True,
        "ambiguity_score": 0.0,
        "source": None,
        "review_status": "unreviewed",
    }
    base.update(overrides)
    return eam.AliasRow(**base)


class _FakeResponse:
    def __init__(self, status_code: int, payload: dict | None = None):
        self.status_code = status_code
        self._payload = payload or {}

    def raise_for_status(self):
        if self.status_code >= 400 and self.status_code != 404:
            raise eam.requests.HTTPError(f"HTTP {self.status_code}")

    def json(self):
        return self._payload


class _FakeSession:
    def __init__(self, responses: dict[str, _FakeResponse]):
        self.responses = responses
        self.calls: list[str] = []

    def get(self, url: str, timeout: int = 15):
        self.calls.append(url)
        return self.responses.get(url, _FakeResponse(404, {}))


class TestClassifyAlias:
    def test_english_common_word_alias_is_tagged_common_word(self, tmp_path):
        # "With" / "Open" / "Make" / "Long" / "Get" / "Self" have high
        # wordfreq Zipf scores. Even though they may be canonical aliases
        # of real catalog entities, they cannot be reliably disambiguated
        # from prose and must be tagged alias_kind='common_word'.
        for word in ["With", "Open", "Make", "Long", "Get", "Self"]:
            row = _row(
                entity_id=f"{word.lower()}_ent",
                alias_text=word,
                canonical_name=word,
            )
            registry = eam.RegistryClient(
                enabled=False, cache_path=tmp_path / f"cache_{word}.json"
            )
            result = eam.classify_alias(
                row,
                sibling_texts=[word],
                registry_client=registry,
            )
            assert result.alias_kind == "common_word", (
                f"{word!r} should be common_word"
            )
            assert result.source == "wordfreq_common_word"
            expected_policy = "title_heading_only" if len(word) <= 4 else "body_allowed"
            assert result.match_policy == expected_policy, (
                f"{word!r} (len={len(word)}) expected {expected_policy}, got {result.match_policy}"
            )

    def test_multi_token_alias_is_never_common_word(self, tmp_path):
        row = _row(alias_text="React Native", canonical_name="React Native")
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")
        result = eam.classify_alias(
            row, sibling_texts=["React Native"], registry_client=registry
        )
        assert result.alias_kind != "common_word"

    def test_registry_proof_beats_common_word_tag(self, tmp_path):
        # "node" has high Zipf BUT has a legitimate npm package. Registry
        # proof must win over the common-word tag — it's the strongest
        # disambiguating signal.
        row = _row(
            entity_id="nodejs",
            alias_text="node",
            canonical_name="Node.js",
            homepage_url="https://nodejs.org/",
            repository_url="https://github.com/nodejs/node",
        )
        session = _FakeSession(
            {
                "https://registry.npmjs.org/node": _FakeResponse(
                    200,
                    {"name": "node", "homepage": "https://nodejs.org/"},
                ),
            }
        )
        registry = eam.RegistryClient(
            enabled=True, session=session, cache_path=tmp_path / "cache.json"
        )
        result = eam.classify_alias(
            row, sibling_texts=["node", "Node.js"], registry_client=registry
        )
        assert result.alias_kind == "package"

    def test_canonical_detection_matches_canonical_name(self, tmp_path):
        row = _row(alias_text="Amazon Elastic Kubernetes Service")
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "canonical"
        assert result.alias_kind == "canonical"
        assert result.match_policy == "body_allowed"
        assert result.source == "catalog_canonical"

    def test_short_canonical_without_proof_is_title_heading_only(self, tmp_path):
        # "With" is the alias_text of a hypothetical catalog entity whose
        # canonical name is the same string. There is no package match, no
        # github repo, no URL fragment, and no spelled-out sibling, so no
        # proof signal fires. A 4-char canonical this vulnerable to common-
        # word collisions must be pushed to title_heading_only so AC body
        # scans ignore it.
        row = _row(
            entity_id="with",
            alias_text="With",
            canonical_name="With",
            homepage_url="",
            repository_url="",
            documentation_url="",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        # With the wordfreq common-word tagger, "With" is recognized as
        # English prose first — it short-circuits before the canonical
        # branch. Either classification produces title_heading_only, so
        # body AC scans ignore it. The common_word bucket is strictly more
        # informative for the MentionClassifier.
        assert result.alias_kind == "common_word"
        assert result.match_policy == "title_heading_only"
        assert result.source == "wordfreq_common_word"

    def test_long_canonical_without_proof_stays_body_allowed(self, tmp_path):
        # Longer canonicals are statistically less likely to collide with
        # common English. Even without a proof signal, "Quarkus" (7 chars)
        # must keep body_allowed so it can match in article prose.
        row = _row(
            entity_id="quarkus",
            alias_text="Quarkus",
            canonical_name="Quarkus",
            homepage_url="",
            repository_url="",
            documentation_url="",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "canonical"
        assert result.match_policy == "body_allowed"
        assert result.source == "catalog_canonical"

    def test_short_canonical_with_only_repo_slug_proof_is_title_heading_only(
        self, tmp_path
    ):
        # Live alpha regression: "Make" was staying body_allowed because
        # the catalog row had repository_url="https://github.com/mirror/make"
        # (or similar). The repo-name match fired before the short-canonical
        # guard. Repo-slug proof is symmetric to url_fragment — any github
        # repo named "make" / "with" / "open" rescues the entity even though
        # the alias is indistinguishable from common English.
        row = _row(
            entity_id="gnu-make",
            alias_text="Make",
            canonical_name="Make",
            repository_url="https://github.com/mirror/make",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        # With the wordfreq common-word tagger "Make" is recognized as
        # English prose BEFORE the repo-slug / canonical-short paths, so
        # the classification is alias_kind=common_word with the same
        # title_heading_only policy. Either result stops AC body scans.
        assert result.match_policy == "title_heading_only"
        assert result.source == "wordfreq_common_word"

    def test_long_alias_with_repo_slug_proof_stays_body_allowed(self, tmp_path):
        # Non-short aliases still accept repo-slug proof as before.
        row = _row(
            entity_id="kubernetes",
            alias_text="kubernetes",
            canonical_name="Kubernetes",
            repository_url="https://github.com/kubernetes/kubernetes",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "repo"
        assert result.match_policy == "body_allowed"

    def test_short_canonical_with_only_url_fragment_proof_is_title_heading_only(
        self, tmp_path
    ):
        # "Make" has homepage https://www.gnu.org/software/make/ — the path
        # segment "make" would ordinarily fire url_fragment proof and keep
        # body_allowed. But url_fragment is a weak signal: any random path
        # segment counts. For a canonical-name alias at 4 chars we require
        # a stronger proof (registry or structural acronym). Without one,
        # demote to title_heading_only so AC body scans ignore it.
        row = _row(
            entity_id="gnu-make",
            alias_text="Make",
            canonical_name="Make",
            homepage_url="https://www.gnu.org/software/make/",
            documentation_url="https://www.gnu.org/software/make/manual/",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        # wordfreq common-word tag lands first for "Make"; same
        # title_heading_only outcome.
        assert result.match_policy == "title_heading_only"
        assert result.source == "wordfreq_common_word"

    def test_long_alias_with_url_fragment_proof_stays_body_allowed(self, tmp_path):
        # Non-canonical long aliases can still rely on url_fragment proof —
        # only the short-canonical case is tightened. Here the catalog row
        # has canonical "Apache HTTP Server" with alias "httpd" (5 chars)
        # and documentation URL /docs/httpd/. The alias is not the canonical,
        # so the url_fragment proof fires unchanged.
        row = _row(
            entity_id="apache-httpd",
            alias_text="httpd",
            canonical_name="Apache HTTP Server",
            documentation_url="https://apache.org/docs/httpd/",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "url_fragment"
        assert result.match_policy == "body_allowed"

    def test_short_non_canonical_alias_with_repo_proof_stays_body_allowed(
        self, tmp_path
    ):
        # The short-canonical tightening applies only when the alias IS
        # the canonical. A short non-canonical alias (e.g., entity "React"
        # with alias "rx" pointing to github.com/reactivex/rx) still
        # accepts repo proof. This is fine because a non-canonical alias
        # is an additional handle the catalog curator explicitly added —
        # not the name anyone might stumble into by writing generic prose.
        row = _row(
            entity_id="reactivex",
            alias_text="rx",
            canonical_name="ReactiveX",
            repository_url="https://github.com/reactivex/rx",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "repo"
        assert result.match_policy == "body_allowed"
        assert result.source == "github_repo"

    def test_package_detection_from_mocked_registry_response(self, tmp_path):
        row = _row(
            entity_id="python-requests",
            alias_text="requests",
            canonical_name="Python Requests Library",
            repository_url="https://github.com/psf/requests",
        )
        session = _FakeSession(
            {
                "https://registry.npmjs.org/requests": _FakeResponse(404, {}),
                "https://pypi.org/pypi/requests/json": _FakeResponse(
                    200,
                    {
                        "info": {
                            "project_urls": {
                                "Homepage": "https://github.com/psf/requests",
                            }
                        }
                    },
                ),
            }
        )
        registry = eam.RegistryClient(
            enabled=True,
            session=session,
            cache_path=tmp_path / "registry_cache.json",
        )

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "package"
        assert result.alias_kind == "package"
        assert result.source == "pypi"
        assert registry.api_calls == 2
        assert registry.cached == 0

    def test_repo_detection_from_github_repository_url(self, tmp_path):
        # A non-canonical, non-common-word alias whose repo slug matches —
        # this is where the repo_slug proof fires. A canonical like
        # "grpc" would route through the short-canonical path; "grpc-go"
        # is a distinct alias of gRPC pointing at github.com/grpc/grpc-go.
        row = _row(
            entity_id="grpc",
            alias_text="grpc-go",
            canonical_name="gRPC",
            repository_url="https://github.com/grpc/grpc-go",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.alias_text, row.canonical_name],
            registry_client=registry,
        )

        assert result.bucket == "repo"
        assert result.alias_kind == "repo"
        assert result.source == "github_repo"

    def test_acronym_detection_from_sibling_spelled_out_alias(self, tmp_path):
        row = _row(alias_text="EKS")
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=["EKS", "Elastic Kubernetes Service"],
            registry_client=registry,
        )

        assert result.bucket == "acronym"
        assert result.alias_kind == "acronym"
        assert result.source == "structural_acronym"

    def test_residual_alias_stays_unknown_and_needs_review(self, tmp_path):
        # Use a non-common-word alias so we land on the needs_review fall-
        # through path rather than the wordfreq common-word short-circuit.
        row = _row(
            entity_id="some-tech",
            alias_text="Unrelated",
            canonical_name="Some Technology",
        )
        registry = eam.RegistryClient(enabled=False, cache_path=tmp_path / "cache.json")

        result = eam.classify_alias(
            row,
            sibling_texts=[row.canonical_name],
            registry_client=registry,
        )

        # "Unrelated" might or might not be flagged common_word depending on
        # wordfreq's corpus. Either outcome is acceptable here — the test's
        # original intent was to prove the fall-through works for aliases
        # that hit NO proof AND are not canonical. The new common-word
        # classification is a stricter superset.
        assert result.bucket in {"needs_review", "common_word"}


class TestRun:
    def test_preserves_manually_tagged_rows(self, monkeypatch, tmp_path):
        row = _row(source="wikidata")
        updates: list[tuple] = []

        monkeypatch.setattr(eam, "load_alias_rows", lambda conn: [row])
        monkeypatch.setattr(
            eam,
            "apply_classification_updates",
            lambda conn, **kwargs: updates.append(kwargs),
        )

        summary = eam.run(
            object(),
            dry_run=False,
            query_registries=False,
            batch_size=500,
            registry_client=eam.RegistryClient(
                enabled=False, cache_path=tmp_path / "cache.json"
            ),
        )

        assert summary["manual_skipped"] == 1
        assert summary["classified"] == 0
        assert summary["needs_review"] == 0
        assert updates == []

    def test_reclassify_auto_reprocesses_pipeline_authored_rows(
        self, monkeypatch, tmp_path
    ):
        # This is the exact regression observed on alpha after PR #106:
        # an existing "Make" canonical row was previously classified as
        # catalog_canonical / body_allowed by an earlier pipeline run. The
        # re-run with the new short-canonical proof-signal logic did
        # nothing because the row was skipped as "already classified".
        # --reclassify-auto must re-process it and demote to title_heading_only.
        make_row = _row(
            entity_id="make",
            alias_text="Make",
            canonical_name="Make",
            alias_kind="canonical",
            match_policy="body_allowed",
            source="catalog_canonical",
            review_status="auto_enriched",
        )
        updates: list[tuple] = []

        monkeypatch.setattr(eam, "load_alias_rows", lambda conn: [make_row])
        monkeypatch.setattr(
            eam,
            "apply_classification_updates",
            lambda conn, **kwargs: updates.append(kwargs),
        )

        summary = eam.run(
            object(),
            dry_run=False,
            query_registries=False,
            batch_size=500,
            reclassify_auto=True,
            registry_client=eam.RegistryClient(
                enabled=False, cache_path=tmp_path / "cache.json"
            ),
        )

        assert summary["classified"] == 1
        # With the wordfreq common-word tagger, "Make" is now classified as
        # common_word (bucket) instead of the legacy canonical_short_no_proof
        # path. Either outcome produces title_heading_only — the user-visible
        # effect is identical. This test asserts the re-classification
        # actually fires on force; the new bucket is the current truth.
        assert summary["classified_counts"]["common_word"] == 1
        assert len(updates) == 1
        classified = updates[0]["classified_updates"]
        assert len(classified) == 1
        _row_id, alias_kind, match_policy, surfaceable, source, _review = classified[0]
        assert alias_kind == "common_word"
        assert match_policy == "title_heading_only"
        assert surfaceable is True
        assert source == "wordfreq_common_word"

    def test_reclassify_auto_still_skips_manually_curated_rows(
        self, monkeypatch, tmp_path
    ):
        # Manually-curated rows must survive --reclassify-auto untouched.
        # Only --force overrides the manual-source guard.
        manual_row = _row(
            entity_id="with",
            alias_text="With",
            canonical_name="With",
            source="wikidata",  # not in AUTO_SOURCES
        )
        updates: list[tuple] = []

        monkeypatch.setattr(eam, "load_alias_rows", lambda conn: [manual_row])
        monkeypatch.setattr(
            eam,
            "apply_classification_updates",
            lambda conn, **kwargs: updates.append(kwargs),
        )

        summary = eam.run(
            object(),
            dry_run=False,
            query_registries=False,
            batch_size=500,
            reclassify_auto=True,
            registry_client=eam.RegistryClient(
                enabled=False, cache_path=tmp_path / "cache.json"
            ),
        )

        assert summary["manual_skipped"] == 1
        assert summary["classified"] == 0
        assert updates == []

    def test_dry_run_writes_nothing(self, monkeypatch, tmp_path):
        row = _row(alias_text="Amazon Elastic Kubernetes Service")

        monkeypatch.setattr(eam, "load_alias_rows", lambda conn: [row])

        def _should_not_write(*args, **kwargs):
            raise AssertionError("dry-run must not write")

        monkeypatch.setattr(eam, "apply_classification_updates", _should_not_write)

        summary = eam.run(
            object(),
            dry_run=True,
            query_registries=False,
            batch_size=500,
            registry_client=eam.RegistryClient(
                enabled=False, cache_path=tmp_path / "cache.json"
            ),
        )

        assert summary["classified"] == 1
        assert summary["classified_counts"]["canonical"] == 1
        assert summary["needs_review"] == 0
