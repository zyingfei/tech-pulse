CREATE TABLE entity_snapshot_signal (
    id BIGSERIAL PRIMARY KEY,
    tech_id TEXT NOT NULL REFERENCES technology(id) ON DELETE CASCADE,
    source TEXT NOT NULL,
    signal_type TEXT NOT NULL,
    value DOUBLE PRECISION NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    source_run_id TEXT,
    metadata JSONB,
    UNIQUE (tech_id, source, signal_type, observed_at)
);

CREATE INDEX idx_entity_snapshot_signal_lookup
    ON entity_snapshot_signal (tech_id, signal_type, observed_at DESC);

DELETE FROM trend_metric WHERE metric_type = 'gh_events';
