-- Add homepage_url + repository_url columns to technology.
--
-- The GraphQL Technology type + Entity gRPC proto have exposed these
-- fields since baseline but the backing DB had no columns, so every
-- frontend call returned null.  Wikidata has the data (P856 homepage,
-- P1324 source-code repo), GitHub's HF dataset implies it from
-- repo_name, and the curated seed can carry it directly.
--
-- Rollback: ALTER TABLE technology DROP COLUMN homepage_url, DROP COLUMN repository_url;

ALTER TABLE technology
    ADD COLUMN IF NOT EXISTS homepage_url TEXT,
    ADD COLUMN IF NOT EXISTS repository_url TEXT;
