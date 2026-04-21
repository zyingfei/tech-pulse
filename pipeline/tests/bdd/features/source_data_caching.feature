Feature: Durable caching of ingested source data
  As a pipeline operator running on a self-hosted CI runner
  I want freshly-ingested parquet files to be mirrored to a cache outside the runner workspace
  So that partial-stage re-runs survive runner workspace cleanups

  Background:
    Given a clean workspace directory
    And a durable cache root outside the workspace

  Scenario: A newly-produced parquet is mirrored into the cache
    Given an ingest step has just written "data/tech_entities_wikidata.parquet"
    When the cache mirror is invoked for that file
    Then the cache contains an identical copy at "parquet/default/tech_entities_wikidata.parquet"

  Scenario: Cached parquet survives a runner cleanup
    Given an ingest step has just written "data/survey_signals.parquet"
    And the cache mirror has been invoked
    When the runner wipes the workspace copy
    Then the freshness check restores the file from the cache
    And the restored file has the same contents as the original

  Scenario: Mirror is a no-op when caching is disabled
    Given the durable cache root is not configured
    When the cache mirror is invoked for a parquet that exists on disk
    Then no cache copy is written
    And the mirror operation reports no target path
