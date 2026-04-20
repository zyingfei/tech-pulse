-- V6: Feature definitions for feature_set v2.
--
-- Registers all multi-window trend features, graph features, and serving features.
-- Each row provides the FK target for entity_feature(feature_set_version, feature_name).

INSERT INTO feature_definition (id, feature_set_version, feature_name, feature_order, data_type, owner, description) VALUES
-- Trend features: growth (per window)
('feat-v2-01', 'v2', 'growth_7d',       1,  'float', 'pipeline', '7-day growth rate (recent 2w vs prior 4w)'),
('feat-v2-02', 'v2', 'growth_30d',      2,  'float', 'pipeline', '30-day growth rate'),
('feat-v2-03', 'v2', 'growth_90d',      3,  'float', 'pipeline', '90-day growth rate'),
-- Trend features: momentum (per window)
('feat-v2-04', 'v2', 'momentum_7d',     4,  'float', 'pipeline', '7-day momentum (EW log-space slope)'),
('feat-v2-05', 'v2', 'momentum_30d',    5,  'float', 'pipeline', '30-day momentum (EW log-space slope)'),
('feat-v2-06', 'v2', 'momentum_90d',    6,  'float', 'pipeline', '90-day momentum (EW log-space slope)'),
-- Trend features: breakout (per window)
('feat-v2-07', 'v2', 'breakout_7d',     7,  'float', 'pipeline', '7-day breakout detection (z-score spike)'),
('feat-v2-08', 'v2', 'breakout_30d',    8,  'float', 'pipeline', '30-day breakout detection'),
('feat-v2-09', 'v2', 'breakout_90d',    9,  'float', 'pipeline', '90-day breakout detection'),
-- Trend features: confidence (per window)
('feat-v2-10', 'v2', 'confidence_7d',   10, 'float', 'pipeline', '7-day evidence confidence (log-scaled event count)'),
('feat-v2-11', 'v2', 'confidence_30d',  11, 'float', 'pipeline', '30-day evidence confidence'),
('feat-v2-12', 'v2', 'confidence_90d',  12, 'float', 'pipeline', '90-day evidence confidence'),
-- Graph features
('feat-v2-13', 'v2', 'pagerank',        13, 'float', 'offline_feature', 'PageRank centrality (damping=0.85)'),
('feat-v2-14', 'v2', 'bridge_score',    14, 'float', 'offline_feature', 'Normalized betweenness centrality'),
('feat-v2-15', 'v2', 'community_size',  15, 'int',   'offline_feature', 'Louvain community size'),
-- Serving/online features
('feat-v2-16', 'v2', 'freshness_score',      16, 'float', 'recommendation', 'Recent activity signal (Redis-derived)'),
('feat-v2-17', 'v2', 'semantic_similarity',   17, 'float', 'recommendation', 'Query-entity embedding similarity');
