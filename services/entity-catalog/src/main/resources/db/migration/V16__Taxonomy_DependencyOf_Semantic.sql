-- V16: Phantom-entity suppression + taxonomy terms for dependency_of and
-- semantically_related relation types.
--
-- Part 1: non-destructive suppression column on `technology` plus a partial
-- index so serving queries can cheaply filter `suppressed_at IS NULL`.
--
-- Part 2: seed relation taxonomy terms introduced by data-quality-v1:
--   * dependency_of       — inverse of depends_on (extract_dependency_edges.py
--     now emits both directions).
--   * semantically_related — embedding-derived edges added in Stream C.
--
-- Reversible: clearing `suppressed_at` un-suppresses an entity. No DELETE.

-- ============================================================
-- 1. Phantom-entity suppression column on `technology`
-- ============================================================
ALTER TABLE technology
    ADD COLUMN IF NOT EXISTS suppressed_at TIMESTAMPTZ NULL;

-- Partial index so `WHERE suppressed_at IS NULL` queries stay cheap even
-- after a cleanup run marks many rows. The index is on the NULL subset
-- only — suppressed rows are read rarely (admin / audit paths).
CREATE INDEX IF NOT EXISTS idx_technology_suppressed_at_null
    ON technology (id)
    WHERE suppressed_at IS NULL;

-- ============================================================
-- 2. Seed relation taxonomy terms
-- ============================================================
-- Shape mirrors V1's existing rel-dep / rel-uses / rel-alt rows.
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
    ('rel-dep-of', 'relation', 'dependency_of',        'Dependency Of',
     'Inverse of depends_on — technology B is a dependency of technology A'),
    ('rel-sim',    'relation', 'semantically_related', 'Semantically Related',
     'Technologies whose embedding vectors are cosine-similar above threshold')
ON CONFLICT (taxonomy_type, term_key) DO NOTHING;

-- ============================================================
-- 3. technology_alias: add alias_type column for source attribution
-- ============================================================
-- Stream B (Wikidata P1449) distinguishes `altlabel` from `nickname` at the
-- ingest layer but the alias_type column didn't exist in V1–V15. Add it as
-- a nullable TEXT column; existing rows default to NULL (unknown provenance).
-- Stream B's follow-up ingest run will backfill the column for new rows;
-- existing rows can be backfilled later if/when we care.
ALTER TABLE technology_alias
    ADD COLUMN IF NOT EXISTS alias_type TEXT NULL;

-- Index so BDD `WHERE alias_type='nickname'` and future source-attribution
-- queries stay cheap.
CREATE INDEX IF NOT EXISTS idx_technology_alias_alias_type
    ON technology_alias (alias_type)
    WHERE alias_type IS NOT NULL;
