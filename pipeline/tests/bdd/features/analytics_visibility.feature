@live
Feature: Analytics event visibility
  recordAnalyticsEvent(GraphQL) hands the event to streaming-signal which writes
  it both to Redis (freshness) and to the user_event Postgres table (analytics).
  This feature asserts the durable path — dashboards and offline analysis read
  user_event, so a dropped event there is an invisible telemetry gap.

  Scenario: A recorded click event lands in user_event
    When I record an analytics event with type "click" and entity_id "react"
    Then a row with that event_id exists in user_event within 5 seconds
    And the row has event_type "click"
    And the row has entity_id "react"

  Scenario: user_event counters are exposed on /actuator/prometheus
    When I scrape prometheus metrics from the streaming-signal service
    Then the metric "techpulse_user_events_total" is present
