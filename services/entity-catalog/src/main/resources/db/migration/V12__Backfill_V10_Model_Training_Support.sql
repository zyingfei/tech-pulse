-- Idempotent backfill of V10__Model_Training_Support.
--
-- Redundant but required for environments that applied the original
-- fix/backend-data-gaps branch: pre-rebase that branch owned V10
-- (Technology_Urls), so main's V10 (Model_Training_Support) never ran and
-- ranking_policy.model_ref / technology.canonical_name were never added.
-- validate-on-migrate is disabled in application.yml so start-up survives
-- the V10 checksum mismatch; this migration then catches up the missing
-- columns on those environments. IF NOT EXISTS makes it a no-op on
-- environments that did run V10 correctly (fresh installs, anywhere that
-- applied main before this PR).

ALTER TABLE ranking_policy ADD COLUMN IF NOT EXISTS model_ref TEXT;

ALTER TABLE technology ADD COLUMN IF NOT EXISTS canonical_name TEXT;
