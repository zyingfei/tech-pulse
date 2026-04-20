-- Add unique constraint on trend_metric so pipeline upserts are idempotent.
-- Using CREATE UNIQUE INDEX to tolerate multiple NULL timestamps gracefully.
CREATE UNIQUE INDEX IF NOT EXISTS trend_metric_tech_type_ts_uidx
    ON trend_metric (tech_id, metric_type, timestamp);
