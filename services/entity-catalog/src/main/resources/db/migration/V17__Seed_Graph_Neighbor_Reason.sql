INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description)
SELECT
    'reason-graph-neighbor',
    'reason',
    'graph_neighbor',
    'Graph Neighbor',
    'Technology was surfaced from the seed entity adjacency graph'
WHERE NOT EXISTS (
    SELECT 1
    FROM taxonomy_term
    WHERE taxonomy_type = 'reason'
      AND term_key = 'graph_neighbor'
);
