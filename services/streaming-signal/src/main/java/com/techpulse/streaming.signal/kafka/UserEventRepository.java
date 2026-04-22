package com.techpulse.streaming.signal.kafka;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Durable event store for frontend analytics. One row per event — append-only. Dashboards and
 * offline analysis query this table; the Redis freshness/session counters continue to serve
 * low-latency ranking signals.
 */
@Repository
public class UserEventRepository {
    private static final Logger log = LoggerFactory.getLogger(UserEventRepository.class);
    private static final String INSERT_SQL =
            """
            INSERT INTO user_event
                (event_id, visitor_id, session_id, event_type, entity_id,
                 query, position, source, payload_json, schema_version, occurred_at, request_id)
            VALUES
                (:event_id, :visitor_id, :session_id, :event_type, :entity_id,
                 :query, :position, :source, CAST(:payload_json AS jsonb), :schema_version, :occurred_at, :request_id)
            ON CONFLICT (event_id) DO NOTHING
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public UserEventRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(UserEventPublisher.EventRecord event) {
        // event_id is assigned once by UserEventPublisher before the Kafka
        // send, so the GraphQL response, the Kafka message, and this row
        // share one id. Fall back to a fresh UUID only for ancient Kafka
        // messages that pre-date the event_id field.
        UUID id;
        try {
            id =
                    event.eventId() != null && !event.eventId().isBlank()
                            ? UUID.fromString(event.eventId())
                            : UUID.randomUUID();
        } catch (IllegalArgumentException ex) {
            log.warn(
                    "[user_event] incoming event_id={} is not a UUID; generating fresh",
                    event.eventId());
            id = UUID.randomUUID();
        }
        MapSqlParameterSource p = new MapSqlParameterSource();
        p.addValue("event_id", id);
        p.addValue("visitor_id", trim(event.visitorId()));
        p.addValue("session_id", trim(event.sessionId()));
        p.addValue("event_type", trim(event.eventType()));
        p.addValue("entity_id", nullIfBlank(event.entityId()));
        p.addValue("query", nullIfBlank(event.query()));
        p.addValue("position", event.position() > 0 ? event.position() : null);
        p.addValue("source", nullIfBlank(event.source()));
        p.addValue("payload_json", nullIfBlank(event.payloadJson()));
        p.addValue(
                "schema_version",
                event.schemaVersion() == null || event.schemaVersion().isBlank()
                        ? "v1"
                        : event.schemaVersion());
        p.addValue("occurred_at", toOffsetDateTime(event.occurredAt()));
        p.addValue("request_id", nullIfBlank(event.requestId()));
        try {
            jdbc.update(INSERT_SQL, p);
        } catch (Exception e) {
            log.warn(
                    "[user_event] insert failed event_type={} entity_id={} err={}",
                    event.eventType(),
                    event.entityId(),
                    e.getMessage());
            throw e;
        }
        return id;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String nullIfBlank(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static OffsetDateTime toOffsetDateTime(String iso) {
        if (iso == null || iso.isBlank()) {
            return OffsetDateTime.now(ZoneOffset.UTC);
        }
        try {
            return OffsetDateTime.parse(iso);
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(iso).atOffset(ZoneOffset.UTC);
            } catch (DateTimeParseException ex) {
                log.warn("[user_event] unparseable occurred_at='{}' — falling back to now", iso);
                return OffsetDateTime.now(ZoneOffset.UTC);
            }
        }
    }
}
