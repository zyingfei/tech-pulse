-- Durable analytics event store.
-- Frontend emits search / click / view events via
-- recordAnalyticsEvent(GraphQL) → streaming-signal(gRPC) → Kafka → consumer.
-- Before this migration the consumer wrote only to Redis (session/freshness
-- counters). Events were invisible to dashboards and offline analysis.
-- This table is append-only; the consumer inserts one row per event.

CREATE TABLE IF NOT EXISTS user_event (
    event_id      UUID PRIMARY KEY,
    visitor_id    TEXT    NOT NULL,
    session_id    TEXT    NOT NULL,
    event_type    TEXT    NOT NULL,
    entity_id     TEXT,
    query         TEXT,
    position      INT,
    source        TEXT,
    payload_json  JSONB,
    schema_version TEXT   NOT NULL DEFAULT 'v1',
    occurred_at   TIMESTAMPTZ NOT NULL,
    received_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_user_event_type_time
    ON user_event (event_type, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_user_event_visitor_time
    ON user_event (visitor_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_user_event_entity_time
    ON user_event (entity_id, occurred_at DESC)
    WHERE entity_id IS NOT NULL;
