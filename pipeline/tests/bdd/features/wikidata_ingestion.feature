Feature: Wikidata ingestion contract
  Silent data loss used to be easy: a wrong QID would run for 2 minutes
  and return 0 rows without anyone noticing.  Every category now emits a
  health record so operators can see exactly what happened, and the
  query builder supports two modes (class_root + has_use) to cover both
  "is-a-class-of" and "is-used-for-activity" categorisations on Wikidata.

  Scenario: Every configured QID has a known query mode
    Given the CATEGORIES list
    Then every category has mode 'class_root' or 'has_use'
    And no two categories share a QID
    And both modes are represented

  Scenario: class_root queries use the UNION driver, not FILTER EXISTS
    Given a class_root category Q9143 labelled "programming language"
    When I build the SPARQL query with limit 100
    Then the query contains "wdt:P31/wdt:P279*"
    And the query contains a UNION over P277, P178 and P1324
    And the query does not contain "FILTER(EXISTS"

  Scenario: has_use queries use P366 + software-class constraint
    Given a has_use category Q2727468 labelled "build automation"
    When I build the SPARQL query with limit 100
    Then the query contains "wdt:P366"
    And the query constrains to software, free software or open-source software

  Scenario: A QID whose actual label does not match is skipped with qid_mismatch
    Given a category Q28539 declared as "web server"
    And Wikidata reports the English label for Q28539 as "Karrharde"
    When ingestion runs for that category
    Then no SPARQL category query is executed
    And the health record has status "qid_mismatch"
    And the health record notes the unexpected label

  Scenario: An empty successful query is flagged as 'empty'
    Given a category that returns zero bindings
    When ingestion runs for that category
    Then the health record has status "empty"

  Scenario: Hitting the per-category limit is flagged as 'truncated'
    Given a category that returns exactly 100 bindings for limit 100
    When ingestion runs for that category
    Then the health record has status "truncated"
    And the health record note suggests raising PIPELINE_WIKIDATA_LIMIT

  Scenario: Summarised health report counts categories by status
    Given 3 health records with statuses ok and ok and empty
    When the report is summarised
    Then the summary lists 3 total categories
    And the summary shows 2 categories with status ok
    And the summary shows 1 category with status empty

  Scenario: A checkpointed QID is resumed without issuing SPARQL
    Given a category Q9143 has a persisted checkpoint with 2 rows
    When ingestion runs for that category with a checkpoint
    Then no SPARQL call is issued
    And the resumed rows come from the checkpoint
    And the health record has status "checkpoint"
