# QualityOps F — Data + index quality gates

**Depends on:** A.
**Integration branch:** `feat/browser-qualityops-spine`.

## Deliverables

1. `pipeline/src/quality/catalog_gates.py` — validates:
   - Every curated_aliases.yaml canonical has a
     curated_technologies.yaml entry (already in
     `test_curated_aliases_invariant.py`; promote into a runnable
     gate with `quality-run/v1` output).
   - Every catalog row has a non-null `canonical_name` / `name` —
     closes bd `tech-pulse-wl26` (UUID-label hydration regression
     found during validation).
   - No catalog row has `tech_relevance_score=0.65` AND
     `quality_score<0.6` AND `entity_type` in the positive set —
     catches the BALL-class pattern the bridge filter drops.
2. `scripts/quality/index_gates.sh` — sanity-checks the Meilisearch
   alias dictionary:
   - Every canonical in `data/seeds/curated_technologies.yaml` is
     searchable by its display name.
   - No alias entry points at a missing canonical (loud alias-skip
     extension of #131).
   - Closes bd `tech-pulse-...` (Grafana / etcd / Go alias gap).
3. Register both under Tier 1 in `quality/registry.yaml`.
4. Both emit `quality-run/v1` JSON; failures include the specific
   row IDs so operators can re-seed without grep-ing.

## Acceptance

- `bash scripts/quality/run.sh --suite catalog_gates` passes on the
  current seed state.
- Intentionally break the invariants (e.g. remove Kubernetes from
  `curated_technologies.yaml`), confirm the gate fails loudly with
  actionable output.
- No production code changes — gates are read-only.

## Non-goals

- No seed expansion in this PR — gates first, then follow-up PRs
  close the two bd issues above.
- No pipeline re-run; gates run offline against the seed files.
