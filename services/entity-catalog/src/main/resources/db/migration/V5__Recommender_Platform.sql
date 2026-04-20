-- V5: Recommender Platform foundation.
--
-- Adds:
--   - entity_feature (Feast-inspired normalized feature store)
--   - active_feature_snapshot (explicit promotion gate)
--   - evaluation_report (first-class platform artifact)
--   - Surface column on ranking_policy
--   - MLflow-style model_registry extensions
--   - New category seeds for Wikidata entity types

-- feature_snapshot already exists (V1). Add created_by column for provenance.
ALTER TABLE feature_snapshot ADD COLUMN IF NOT EXISTS created_by TEXT;

-- Feast-inspired normalized feature store.
-- Adding new features/windows/sources = inserting rows, not ALTER TABLE.
CREATE TABLE entity_feature (
    tech_id              TEXT NOT NULL REFERENCES technology(id) ON DELETE CASCADE,
    snapshot_ver         TEXT NOT NULL REFERENCES feature_snapshot(version),
    feature_set_version  TEXT NOT NULL,
    feature_name         TEXT NOT NULL,
    source_key           TEXT NOT NULL,       -- 'hn_mentions', 'github_commits', 'composite', 'graph'
    value                DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    confidence           DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    computed_at          TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tech_id, snapshot_ver, feature_set_version, feature_name, source_key),
    FOREIGN KEY (feature_set_version, feature_name)
        REFERENCES feature_definition(feature_set_version, feature_name)
);

CREATE INDEX idx_ef_snapshot ON entity_feature(snapshot_ver);
CREATE INDEX idx_ef_tech ON entity_feature(tech_id);

-- Explicit active snapshot promotion.
-- Serving reads promoted snapshot, NOT MAX(snapshot_ver).
CREATE TABLE active_feature_snapshot (
    surface              TEXT NOT NULL,       -- 'trending_now', 'discover', 'default'
    snapshot_ver         TEXT NOT NULL REFERENCES feature_snapshot(version),
    feature_set_version  TEXT NOT NULL,
    activated_at         TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    activated_by         TEXT,                -- 'promote_feature_snapshot.py', 'manual', 'bootstrap'
    evaluation_report_id TEXT,
    PRIMARY KEY (surface)
);

-- Evaluation as first-class platform artifact.
CREATE TABLE evaluation_report (
    id                       TEXT PRIMARY KEY,
    feature_snapshot_ver     TEXT NOT NULL REFERENCES feature_snapshot(version),
    feature_set_ver          TEXT NOT NULL,
    policy_version           TEXT,
    candidate_config_version TEXT,
    model_id                 TEXT,
    surface                  TEXT,
    metrics                  JSONB NOT NULL,
    top_k_snapshot           JSONB,
    baseline_id              TEXT REFERENCES evaluation_report(id),
    created_at               TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP
);

-- Surface column on ranking_policy for surface-specific policies.
ALTER TABLE ranking_policy ADD COLUMN IF NOT EXISTS surface TEXT;

-- MLflow-inspired model registry extensions.
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS alias TEXT;
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS training_run_id TEXT;
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS feature_snapshot_ver TEXT;
ALTER TABLE model_registry_entry ADD COLUMN IF NOT EXISTS evaluation_report_id TEXT;

-- Feature set v2: multi-window trends + graph + confidence.
INSERT INTO feature_set (version, description) VALUES
('v2', 'Multi-window trend features + graph features + confidence')
ON CONFLICT (version) DO NOTHING;

-- New categories for Wikidata entity types.
INSERT INTO category (id, name, description) VALUES
  ('libraries', 'Libraries', 'Reusable software libraries and packages'),
  ('devops', 'DevOps & CI/CD', 'Build automation, deployment, version control'),
  ('monitoring', 'Monitoring & Observability', 'Monitoring, logging, and alerting software'),
  ('search', 'Search & Discovery', 'Search engines and discovery platforms')
ON CONFLICT (id) DO NOTHING;

-- Surface-specific ranking policies (seeded inactive — activated after evaluation in PR 2).
INSERT INTO ranking_policy (version, feature_set_version, weights, is_active, surface) VALUES
('trending-now-v1', 'v2', '{
  "breakout_7d": 0.25, "growth_7d": 0.20, "momentum_7d": 0.15,
  "confidence_7d": 0.10, "growth_30d": 0.10, "pagerank": 0.10,
  "breakout_30d": 0.05, "bridge_score": 0.05
}', FALSE, 'trending_now'),
('discover-v1', 'v2', '{
  "growth_30d": 0.15, "momentum_90d": 0.15, "pagerank": 0.15,
  "semantic_similarity": 0.12, "breakout_7d": 0.10, "bridge_score": 0.10,
  "confidence_30d": 0.08, "freshness_score": 0.08, "growth_90d": 0.07
}', FALSE, 'discover');
