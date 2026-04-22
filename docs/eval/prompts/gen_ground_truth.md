# Generate ground-truth relevance judgments

For each query in the attached CSV (`queries.csv`), produce the top-10
most relevant technology entities from the TechPulse catalog (attached
as `tech_catalog.txt`, one canonical_name per line).

## Output CSV

One header row + up to 10 rows per query:

```
query,rank,expected_canonical_name,relevance,relation_type,reason
```

Columns:
- `query`: copy from input
- `rank`: integer 1 to 10 (fewer if fewer clear matches exist)
- `expected_canonical_name`: MUST exactly match a line in `tech_catalog.txt`
- `relevance`: integer 1-5
  - 5: perfect answer
  - 4: clearly relevant, most users would accept
  - 3: related but not the best answer
  - 2: tangential
  - 1: weak connection
- `relation_type`: one of `{direct_match, alternative, dependency, prerequisite, same_ecosystem, produced_by, runs_on, implements, related_concept}`
- `reason`: one short sentence explaining why this entity at this rank

## Rules

- If fewer than 10 entities clearly fit a query, emit fewer rows — do NOT pad.
- Do NOT invent entities that are absent from the catalog.
- Prefer canonical forms from the catalog over generic descriptions.
- Negative entries in `queries.csv` are hints about what NOT to recommend;
  never list those entities in the output.
- No preamble. No commentary. Only the CSV.
