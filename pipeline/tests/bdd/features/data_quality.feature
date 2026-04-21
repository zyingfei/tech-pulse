@live
Feature: Data-layer health after a pipeline run
  The pipeline is considered usable only when the control-plane tables
  reflect a promoted snapshot that can actually back ranking queries.

  Background:
    Given a database connection is available

  Scenario: An active feature snapshot is promoted for trending_now
    When I look up the active_feature_snapshot row for surface "trending_now"
    Then the row exists
    And the feature_set_version is "v2"

  Scenario: The promoted snapshot has meaningful coverage
    Given an active_feature_snapshot row for surface "trending_now"
    When I count rows in entity_feature for that snapshot
    Then at least 100 distinct entities are covered

  Scenario: Evaluation report exists for the active snapshot
    When I look up the most recent evaluation_report for surface "trending_now"
    Then a report exists
    And coverage is at least 0.5
    And zero_score_rate is at most 0.5
