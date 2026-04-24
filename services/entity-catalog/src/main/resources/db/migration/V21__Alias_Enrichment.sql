ALTER TABLE technology_alias
    ADD COLUMN IF NOT EXISTS match_policy TEXT NOT NULL DEFAULT 'body_allowed',
    ADD COLUMN IF NOT EXISTS alias_kind TEXT NOT NULL DEFAULT 'unknown',
    ADD COLUMN IF NOT EXISTS surfaceable BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS ambiguity_score REAL NOT NULL DEFAULT 0.0,
    ADD COLUMN IF NOT EXISTS source TEXT,
    ADD COLUMN IF NOT EXISTS review_status TEXT NOT NULL DEFAULT 'unreviewed';

COMMENT ON COLUMN technology_alias.match_policy IS
    'Which zones may match this alias. One of: body_allowed, title_heading_only, never_surface, debug_only';
COMMENT ON COLUMN technology_alias.alias_kind IS
    'Shape of the alias string. One of: canonical, acronym, package, repo, url_fragment, common_word, generated, unknown';
COMMENT ON COLUMN technology_alias.surfaceable IS
    'Fast kill switch - false means this alias never emits any candidate';
COMMENT ON COLUMN technology_alias.ambiguity_score IS
    '0.0-1.0. 1.0 = alias string is claimed by many unrelated entities. Higher => suppress body matches.';
COMMENT ON COLUMN technology_alias.source IS
    'Provenance for enrichment metadata, such as catalog_bootstrap or later offline enrichment jobs.';
COMMENT ON COLUMN technology_alias.review_status IS
    'Review state for alias governance metadata, such as unreviewed, approved, or rejected.';

WITH alias_collisions AS (
    SELECT
        LOWER(alias) AS key,
        COUNT(DISTINCT tech_id) AS claimant_count
    FROM technology_alias
    GROUP BY LOWER(alias)
)
UPDATE technology_alias ta
SET ambiguity_score = 1.0 - (1.0 / GREATEST(ac.claimant_count, 1))
FROM alias_collisions ac
WHERE LOWER(ta.alias) = ac.key;

UPDATE technology_alias
SET match_policy = 'title_heading_only'
WHERE (LENGTH(alias) <= 4 AND ambiguity_score >= 0.5)
    OR ambiguity_score >= 0.8;
