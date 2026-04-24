ALTER TABLE technology
  ADD COLUMN IF NOT EXISTS source TEXT,
  ADD COLUMN IF NOT EXISTS entity_type TEXT NOT NULL DEFAULT 'unknown',
  ADD COLUMN IF NOT EXISTS tech_relevance_score REAL NOT NULL DEFAULT 0.5;

COMMENT ON COLUMN technology.entity_type IS
  'programming_language | framework | database | company | service | tool | library | concept | generic_word | unknown';
COMMENT ON COLUMN technology.tech_relevance_score IS
  '0..1; 1.0 = canonical technology, 0.0 = non-tech. Feeds the MentionClassifier.';

-- alias_ambiguity_score already exists on technology_alias (V21).
-- No new alias columns - we already have match_policy, alias_kind, surfaceable, ambiguity_score.

-- Seed default tech_relevance_score for canonical-bootstrap rows so the
-- initial classifier has a floor. Re-run-safe.
UPDATE technology
SET tech_relevance_score = 0.85
WHERE source = 'curated_bootstrap' AND tech_relevance_score = 0.5;

UPDATE technology
SET tech_relevance_score = 0.65
WHERE source IN ('wikidata', 'github') AND tech_relevance_score = 0.5;
