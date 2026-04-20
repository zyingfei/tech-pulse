-- Activate surface-specific ranking policies.
--
-- The trending-now and discover policies were seeded in V5 as inactive.
-- Now that surface routing is wired end-to-end, activate them.
-- The default-prod-v1 policy (surface=NULL) remains the fallback.

UPDATE ranking_policy SET is_active = TRUE WHERE version = 'trending-now-v1';
UPDATE ranking_policy SET is_active = TRUE WHERE version = 'discover-v1';
