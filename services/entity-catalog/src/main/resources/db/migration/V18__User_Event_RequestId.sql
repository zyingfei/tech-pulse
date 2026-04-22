-- V18: add request_id correlation column to user_event.
-- Populated by the streaming-signal consumer when the Kafka event envelope
-- carries it (originating from BrowserAnnotationResponse.metadata.requestId
-- — see docs/architecture/browser-companion-shadow.md §4.2 Layer 3).
ALTER TABLE user_event ADD COLUMN IF NOT EXISTS request_id TEXT;

CREATE INDEX IF NOT EXISTS idx_user_event_request_id
    ON user_event (request_id)
    WHERE request_id IS NOT NULL;
