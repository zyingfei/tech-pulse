-- Model training support: model routing on ranking policies and
-- canonical_name on technology for duplicate detection.
--
-- model_ref allows a ranking_policy to route scoring to a specific
-- model in model_registry_entry (NULL = LinearScorer default).
--
-- canonical_name is needed by evaluate_ranking.py:load_canonical_names()
-- which was added in PR #49 but references a column that no migration
-- previously created.

ALTER TABLE ranking_policy ADD COLUMN IF NOT EXISTS model_ref TEXT;

ALTER TABLE technology ADD COLUMN IF NOT EXISTS canonical_name TEXT;
