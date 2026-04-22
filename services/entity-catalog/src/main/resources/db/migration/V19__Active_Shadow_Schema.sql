-- V19: Active/Shadow scoring schema for Browser Companion (design §2 + §5.3 + §5.4).
-- Folds the Active/Shadow work pack's PR 1 scope into this integration.

-- 1. Extend model_registry_entry with Active/Shadow resolution metadata.
ALTER TABLE model_registry_entry
    ADD COLUMN IF NOT EXISTS surface_scope TEXT,
    ADD COLUMN IF NOT EXISTS model_family TEXT,
    ADD COLUMN IF NOT EXISTS slot TEXT
        CHECK (slot IN ('active', 'shadow', 'candidate', 'archived')),
    ADD COLUMN IF NOT EXISTS runtime TEXT,
    ADD COLUMN IF NOT EXISTS feature_schema_hash TEXT;

-- Backfill slot from legacy status while leaving surface/model family NULL for legacy rows.
UPDATE model_registry_entry
   SET slot = CASE status
                  WHEN 'active' THEN 'active'
                  WHEN 'retired' THEN 'archived'
                  WHEN 'failed' THEN 'archived'
                  ELSE NULL
              END
 WHERE slot IS NULL;

-- At most one active and one shadow model per surface + family.
CREATE UNIQUE INDEX IF NOT EXISTS uq_model_registry_entry_scope_family_slot
    ON model_registry_entry (surface_scope, model_family, slot)
    WHERE slot IN ('active', 'shadow') AND surface_scope IS NOT NULL;

-- 2. Shadow sampling policy.
CREATE TABLE IF NOT EXISTS shadow_sampling_policy (
    surface_scope        TEXT NOT NULL,
    model_family         TEXT NOT NULL,
    enabled              BOOLEAN NOT NULL DEFAULT FALSE,
    sample_rate          DOUBLE PRECISION NOT NULL DEFAULT 0.0
        CHECK (sample_rate >= 0.0 AND sample_rate <= 1.0),
    max_extra_latency_ms INTEGER NOT NULL DEFAULT 200,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (surface_scope, model_family)
);

-- 3. Shadow evaluation observations.
CREATE TABLE IF NOT EXISTS shadow_eval_observation (
    observation_id          BIGSERIAL PRIMARY KEY,
    request_id              TEXT NOT NULL,
    surface_scope           TEXT NOT NULL,
    model_family            TEXT NOT NULL,
    active_model_id         TEXT NOT NULL,
    shadow_model_id         TEXT,
    policy_version          TEXT,
    feature_set_version     TEXT,
    feature_schema_hash     TEXT,
    candidate_set_hash      TEXT,
    active_ranked_ids_json  TEXT,
    shadow_ranked_ids_json  TEXT,
    active_scores_json      TEXT,
    shadow_scores_json      TEXT,
    active_latency_ms       INTEGER,
    shadow_latency_ms       INTEGER,
    clicked_entity_id       TEXT,
    click_rank_active       INTEGER,
    click_rank_shadow       INTEGER,
    error_json              TEXT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_shadow_eval_observation_request_id
    ON shadow_eval_observation (request_id);

CREATE INDEX IF NOT EXISTS idx_shadow_eval_observation_surface_family_created
    ON shadow_eval_observation (surface_scope, model_family, created_at DESC);

-- 4. Slot transition audit log.
CREATE TABLE IF NOT EXISTS model_slot_transition (
    transition_id   BIGSERIAL PRIMARY KEY,
    surface_scope   TEXT,
    model_family    TEXT,
    model_id        TEXT NOT NULL,
    old_slot        TEXT,
    new_slot        TEXT NOT NULL,
    reason          TEXT,
    actor           TEXT,
    transitioned_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_model_slot_transition_model
    ON model_slot_transition (surface_scope, model_family, model_id, transitioned_at DESC);
