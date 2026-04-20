-- V3: Add tech_graph_feature table to store offline-computed graph metrics.
-- Each row represents one entity's feature values for a specific feature_snapshot_version.
-- The recommendation service reads from this table for graph-based features
-- (pagerank, bridge_score, community_size) that cannot be computed at query time.

CREATE TABLE tech_graph_feature (
    tech_id               TEXT        NOT NULL REFERENCES technology(id) ON DELETE CASCADE,
    feature_snapshot_ver  TEXT        NOT NULL,
    feature_set_version   TEXT        NOT NULL REFERENCES feature_set(version),
    pagerank              FLOAT       NOT NULL DEFAULT 0.0,
    bridge_score          FLOAT       NOT NULL DEFAULT 0.0,
    community_size        INTEGER     NOT NULL DEFAULT 0,
    computed_at           TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tech_id, feature_snapshot_ver)
);

CREATE INDEX idx_tech_graph_feature_snapshot
    ON tech_graph_feature(feature_snapshot_ver);
