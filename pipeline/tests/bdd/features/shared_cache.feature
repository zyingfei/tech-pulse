Feature: Shared durable cache at TECHPULSE_CACHE_ROOT
  Downloads from the internet should happen strictly once per source.
  Manual runs, runner jobs, and K8s pipeline pods must all share one
  cache tree — whatever the orchestration context, the cache location
  is controlled by a single env var.

  Scenario: download_with_cache honours TECHPULSE_CACHE_ROOT
    Given a cache directory path "api/wikidata"
    And TECHPULSE_CACHE_ROOT is set to a shared host path
    When the cache path is resolved
    Then the resolved path is a subdirectory of the shared host path
    And the path ends with "api/wikidata"

  Scenario: Absolute cache_dir arguments are left unchanged
    Given a cache directory path "/var/cache/techpulse/api/wikidata"
    And TECHPULSE_CACHE_ROOT is set to a shared host path
    When the cache path is resolved
    Then the resolved path is exactly "/var/cache/techpulse/api/wikidata"

  Scenario: Missing TECHPULSE_CACHE_ROOT falls back to local cache_dir
    Given a cache directory path ".cache/api/wikidata"
    And TECHPULSE_CACHE_ROOT is not set
    When the cache path is resolved
    Then the resolved path is ".cache/api/wikidata"

  Scenario: Cached responses survive a workspace wipe under the shared root
    Given a cached response exists at the shared root
    When the runner workspace copy is wiped
    Then a subsequent download_with_cache call reads from the shared root
    And no HTTP request is issued
