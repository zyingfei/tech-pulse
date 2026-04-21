-- Advance active_feature_set to v2.
--
-- V5 seeded ranking_policy rows (trending-now-v1, discover-v1) that reference
-- feature_set_version='v2'.  V6 registered all v2 feature_definitions.
-- But active_feature_set was never updated from 'v1', so the pipeline runner's
-- load_feature_contract() still joined against v1 definitions while the compute
-- jobs wrote v2 entity_feature rows — a silent schema mismatch.
--
-- This migration aligns the DB with the running pipeline:
--   active_feature_set.feature_set_version = 'v2'
--
-- Rollback: UPDATE active_feature_set SET feature_set_version = 'v1' WHERE id = 'default';

UPDATE active_feature_set
SET feature_set_version = 'v2',
    updated_at = NOW()
WHERE id = 'default';
