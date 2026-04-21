-- Enforce one technology row per lowercased display name.
--
-- Pre-PR-55 the `technology` table accumulated rows across pipeline runs
-- because `load_postgres.py` only dedups within a single batch and the
-- count-based idempotency gate would skip a load when row counts happened
-- to match.  Result: "Gatsby" appeared twice in search, "Oracle Cloud" ditto.
--
-- PR #55 adds a stale-entity cleanup step at load time so the live data
-- stays clean.  This migration belts-and-braces the invariant at the
-- database level so a future loader cannot silently reintroduce dupes.
--
-- Rollback: DROP INDEX IF EXISTS uq_technology_lower_name;

-- Dedupe any pre-existing rows with the same lowercased name.
-- Keep the row with the lexicographically larger id — entity resolution
-- tends to assign longer/more-specific ids to later-seen, more-evidenced
-- clusters, so this roughly prefers the higher-quality row.
DELETE FROM technology a
USING technology b
WHERE a.id < b.id
  AND LOWER(a.name) = LOWER(b.name);

CREATE UNIQUE INDEX uq_technology_lower_name
ON technology (LOWER(name));
