-- V2: Seed registry tables so proto *Ref contracts have concrete backing rows.
-- Covers: taxonomy (category, maturity, granularity, embedding_version),
--         relation, reason, ranking_policy, model_registry_entry, tech_adjacency.

-- ============================================================
-- 1. Taxonomy terms: category mirrors
-- ============================================================
-- The category table (V1) holds display metadata. These taxonomy_term rows
-- let TaxonomyRef category_ref.key resolve against the registry.
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
('cat-languages',      'category', 'languages',      'Programming Languages',  'Core programming languages'),
('cat-backend',        'category', 'backend',        'Backend Frameworks',     'Server-side application frameworks'),
('cat-databases',      'category', 'databases',       'Databases',             'Relational and NoSQL storage systems'),
('cat-infrastructure', 'category', 'infrastructure',  'Infrastructure',        'Cloud, Containers, and Orchestration'),
('cat-streaming',      'category', 'streaming',       'Streaming & Messaging', 'Real-time data processing and messaging'),
('cat-frontend',       'category', 'frontend',        'Frontend',              'Browser-side libraries and frameworks'),
('cat-orchestration',  'category', 'orchestration',   'Data Orchestration',    'Workflow and pipeline management');

-- ============================================================
-- 2. Taxonomy terms: additional maturity levels
-- ============================================================
-- V1 has mature/growing/new. The issue spec requires experimental & declining.
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
('maturity-experimental', 'maturity', 'experimental', 'Experimental', 'Early-stage, pre-production technology'),
('maturity-declining',    'maturity', 'declining',    'Declining',    'Decreasing adoption and community activity');

-- ============================================================
-- 3. Taxonomy terms: granularity (used by TrendService granularity_key)
-- ============================================================
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
('gran-hour',  'granularity', 'hour',  'Hourly',  'Hourly aggregation window'),
('gran-day',   'granularity', 'day',   'Daily',   'Daily aggregation window'),
('gran-week',  'granularity', 'week',  'Weekly',  'Weekly aggregation window'),
('gran-month', 'granularity', 'month', 'Monthly', 'Monthly aggregation window');

-- ============================================================
-- 4. Taxonomy terms: embedding version
-- ============================================================
-- Backing row for the embedding_version_ref on Entity. The Java code currently
-- hard-codes "embedding:v1" — this provides the registry row it points to.
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
('emb-v1', 'embedding_version', 'embedding:v1', 'Embedding v1', 'all-MiniLM-L6-v2 384-dim sentence embeddings');

-- ============================================================
-- 5. Taxonomy terms: additional reason codes
-- ============================================================
-- V1 has trending/popular/fresh. Add breakout, ecosystem_leader, semantic_match.
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
('reason-breakout',         'reason', 'breakout',         'Breakout',         'Technology shows sudden acceleration in adoption'),
('reason-ecosystem-leader', 'reason', 'ecosystem_leader', 'Ecosystem Leader', 'Technology anchors a large dependency graph'),
('reason-semantic-match',   'reason', 'semantic_match',   'Semantic Match',   'High embedding similarity to the query');

-- ============================================================
-- 6. Ranking policy: default-prod-v1
-- ============================================================
-- Weights correspond to feature_definition order in feature_set v1:
-- pagerank, bridge_score, community_size, growth_score, momentum_score,
-- breakout_score, freshness_score, semantic_similarity
INSERT INTO ranking_policy (version, feature_set_version, weights, is_active) VALUES
('default-prod-v1', 'v1', '{
  "pagerank":           0.15,
  "bridge_score":       0.10,
  "community_size":     0.05,
  "growth_score":       0.20,
  "momentum_score":     0.15,
  "breakout_score":     0.10,
  "freshness_score":    0.10,
  "semantic_similarity": 0.15
}', TRUE);

-- ============================================================
-- 7. Model registry: baseline scorer
-- ============================================================
INSERT INTO model_registry_entry (model_id, version, artifact_url, metrics, status) VALUES
('baseline-linear-v1', 'v1', 'builtin://linear-weighted-sum',
 '{"description": "Weighted linear combination of feature values using ranking policy weights", "type": "linear"}',
 'active');

-- ============================================================
-- 8. Tech adjacency seed data (initial graph edges)
-- ============================================================
-- All referenced tech IDs exist in V1 technology table.

-- depends_on
INSERT INTO tech_adjacency (from_tech_id, to_tech_id, relation_type, weight) VALUES
('spring-boot', 'java', 'depends_on', 1.0);

-- used_with
INSERT INTO tech_adjacency (from_tech_id, to_tech_id, relation_type, weight) VALUES
('spring-boot', 'postgresql', 'used_with', 0.9),
('spring-boot', 'redis',      'used_with', 0.8),
('spring-boot', 'kafka',      'used_with', 0.7),
('python',      'airflow',    'used_with', 0.8),
('python',      'postgresql', 'used_with', 0.7),
('kubernetes',  'terraform',  'used_with', 0.8),
('kafka',       'kubernetes', 'used_with', 0.7),
('java',        'spring-boot','used_with', 0.9);

-- alternative_to (bidirectional)
INSERT INTO tech_adjacency (from_tech_id, to_tech_id, relation_type, weight) VALUES
('java',   'python', 'alternative_to', 0.6),
('python', 'java',   'alternative_to', 0.6),
('kafka',  'redis',  'alternative_to', 0.4),
('redis',  'kafka',  'alternative_to', 0.4);
