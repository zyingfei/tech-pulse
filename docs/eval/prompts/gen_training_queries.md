# Generate training queries for TechPulse eval

You are helping build a test benchmark for a developer-focused technology
recommendation system. Produce ~80 queries across 4 slices.

## Slices & quotas

- `trend` (20 queries): natural-language queries a developer types when they
  want to know what's gaining traction. Mix time-agnostic ("new databases")
  with time-anchored ("rust web frameworks 2026").
- `alternative` (20 queries): "X alternative" and longer-form ("Airflow
  alternative for Python pipelines"). Must include at least 5 queries
  where the obvious bad answer is a completely different category
  (for negative testing: "Postgres alternative" should NOT return React).
- `cloud-infra` (20 queries): system-design-flavored ("service mesh
  alternatives", "vector search inside Postgres", "observability stack
  for microservices").
- `company-lineage` (20 queries): "open source from Uber", "what projects
  came from Meta infra", "company that created Kafka".

## Output CSV

One header row + 80 data rows:

```
query,intent,persona,time_context,negative
```

Columns:
- `query`: the literal search string
- `intent`: one of `{trend, alternative, cloud-infra, company-lineage}`
- `persona`: one of `{backend, frontend, ml-infra, data, devops, security, systems, mobile, founder, learner}` or empty
- `time_context`: one of `{current, 2023, 2026, historical}` or empty
- `negative`: empty for positive queries, OR for queries where the wrong
  answer matters, name 1-2 entities that MUST NOT appear in results
  (pipe-separated: `react|vue`)

## Rules

- No preamble. No commentary. Only the CSV.
- Aim for natural developer phrasing, not keyword lists.
- Distribute personas and time_context organically — don't over-label.
- Negative entries are optional per row; use them for `alternative` slice especially.
