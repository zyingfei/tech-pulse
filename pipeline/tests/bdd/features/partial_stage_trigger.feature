Feature: Partial-stage pipeline trigger
  As a pipeline operator
  I want to run only a subset of pipeline stages
  So that I can re-use cached source data instead of re-ingesting from external APIs

  Background:
    Given the ingest, resolve, load, features and index stages are all valid
    And HuggingFace-backed sources are disabled for this scenario
    And the parquet-freshness gate is bypassed

  Scenario: Default run executes every stage
    When I build the pipeline plan with no stage filter
    Then the plan contains steps for every stage
    And no steps are reported as stage-filtered

  Scenario: Partial load-only run skips upstream stages
    When I build the pipeline plan with stages "load,features,index"
    Then the plan only contains steps for the "load", "features" and "index" stages
    And the skipped-steps log mentions "Ingest Wikidata"
    And the skipped-steps log mentions "Resolve Canonical Entities"

  Scenario: Index-only run is a single step
    When I build the pipeline plan with stages "index"
    Then the plan contains exactly one step
    And that step is the "Build Search Index" step

  Scenario: Unknown stage name is rejected eagerly
    When I build the pipeline plan with stages "load,typo_stage"
    Then a ValueError is raised mentioning the bad stage name

  Scenario: spec.stages in PIPELINE_RUN_SPEC_JSON wins over default
    When I build the pipeline plan from a run spec with stages "load,features"
    Then the plan only contains steps for the "load" and "features" stages
