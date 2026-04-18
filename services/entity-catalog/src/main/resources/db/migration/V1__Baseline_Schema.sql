-- Enable pgvector extension
CREATE EXTENSION IF NOT EXISTS vector;

-- Core Data Tables
CREATE TABLE category (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    description TEXT
);

-- Registry-backed taxonomy table (replaces hard-coded enums)
CREATE TABLE taxonomy_term (
    id TEXT PRIMARY KEY,
    taxonomy_type TEXT NOT NULL, -- e.g., 'relation', 'reason', 'maturity'
    term_key TEXT NOT NULL,     -- opaque key, not enum
    label TEXT NOT NULL,
    description TEXT,
    is_active BOOLEAN DEFAULT TRUE,
    UNIQUE(taxonomy_type, term_key)
);

CREATE TABLE technology (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    category_id TEXT REFERENCES category(id),
    quality_score FLOAT DEFAULT 0.0,
    description TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE technology_alias (
    id SERIAL PRIMARY KEY,
    tech_id TEXT REFERENCES technology(id) ON DELETE CASCADE,
    alias TEXT NOT NULL,
    UNIQUE(tech_id, alias)
);

CREATE TABLE technology_embedding (
    tech_id TEXT PRIMARY KEY REFERENCES technology(id) ON DELETE CASCADE,
    embedding vector(384), -- Using 384 for sentence-transformers models
    version TEXT NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE trend_metric (
    id SERIAL PRIMARY KEY,
    tech_id TEXT REFERENCES technology(id) ON DELETE CASCADE,
    metric_type TEXT NOT NULL, -- e.g., 'github_stars', 'hn_mentions', 'so_mentions'
    value FLOAT NOT NULL,
    timestamp TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE trend_summary (
    tech_id TEXT PRIMARY KEY REFERENCES technology(id) ON DELETE CASCADE,
    growth_score FLOAT DEFAULT 0.0,
    momentum_score FLOAT DEFAULT 0.0,
    breakout_score FLOAT DEFAULT 0.0,
    last_updated TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE tech_adjacency (
    from_tech_id TEXT REFERENCES technology(id) ON DELETE CASCADE,
    to_tech_id TEXT REFERENCES technology(id) ON DELETE CASCADE,
    relation_type TEXT NOT NULL, -- e.g., 'depends_on', 'used_with', 'alternative_to'
    weight FLOAT DEFAULT 1.0,
    PRIMARY KEY (from_tech_id, to_tech_id, relation_type)
);

-- Control Plane Versioning Tables

-- Registry-backed taxonomy (replaces hard-coded enums for relation, reason, maturity)
CREATE TABLE taxonomy_term (
    id TEXT PRIMARY KEY,
    taxonomy_type TEXT NOT NULL, -- e.g., 'relation', 'reason', 'maturity'
    term_key TEXT NOT NULL,     -- opaque key, not enum
    label TEXT NOT NULL,
    description TEXT,
    is_active BOOLEAN DEFAULT TRUE,
    UNIQUE(taxonomy_type, term_key)
);

-- Feature registry: versioned contract for ranking inputs (tech-pulse-s7x)
CREATE TABLE feature_definition (
    id TEXT PRIMARY KEY,
    feature_set_version TEXT NOT NULL, -- e.g., 'v1'
    feature_name TEXT NOT NULL,
    feature_order INTEGER NOT NULL,    -- ordered contract position
    data_type TEXT NOT NULL,           -- e.g., 'float', 'int', 'bool'
    owner TEXT NOT NULL,               -- e.g., 'recommendation', 'offline_feature'
    description TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(feature_set_version, feature_name)
);

-- Active feature set pointer (control-plane version pointer pattern)
CREATE TABLE active_feature_set (
    id TEXT PRIMARY KEY DEFAULT 'default',
    feature_set_version TEXT NOT NULL REFERENCES feature_definition(feature_set_version),
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);
    version TEXT PRIMARY KEY,
    snapshot_url TEXT,
    entity_count INTEGER,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE feature_snapshot (
    version TEXT PRIMARY KEY,
    feature_set_name TEXT NOT NULL,
    snapshot_url TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE ranking_policy (
    version TEXT PRIMARY KEY,
    weights JSONB NOT NULL,
    is_active BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE model_registry_entry (
    model_id TEXT PRIMARY KEY,
    version TEXT NOT NULL,
    artifact_url TEXT NOT NULL,
    metrics JSONB,
    status TEXT NOT NULL, -- e.g., 'candidate', 'production', 'archived'
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

-- Seed Initial Data
INSERT INTO category (id, name, description) VALUES
('languages', 'Programming Languages', 'Core programming languages'),
('backend', 'Backend Frameworks', 'Server-side application frameworks'),
('databases', 'Databases', 'Relational and NoSQL storage systems'),
('infrastructure', 'Infrastructure', 'Cloud, Containers, and Orchestration'),
('streaming', 'Streaming & Messaging', 'Real-time data processing and messaging'),
('frontend', 'Frontend', 'Browser-side libraries and frameworks'),
('orchestration', 'Data Orchestration', 'Workflow and pipeline management');

INSERT INTO technology (id, name, category_id, description) VALUES
('java', 'Java', 'languages', 'High-level, class-based, object-oriented programming language.'),
('python', 'Python', 'languages', 'Interpreted high-level programming language for general-purpose programming.'),
('postgresql', 'PostgreSQL', 'databases', 'The worlds most advanced open source relational database.'),
('redis', 'Redis', 'databases', 'Open source, in-memory data structure store, used as a database, cache, and message broker.'),
('kubernetes', 'Kubernetes', 'infrastructure', 'Open-source system for automating deployment, scaling, and management of containerized applications.'),
('react', 'React', 'frontend', 'A JavaScript library for building user interfaces.'),
('kafka', 'Apache Kafka', 'streaming', 'Distributed event store and stream-processing platform.'),
('terraform', 'Terraform', 'infrastructure', 'Infrastructure as Code software tool for building, changing, and versioning infrastructure safely and efficiently.'),
('spring-boot', 'Spring Boot', 'backend', 'Framework that makes it easy to create stand-alone, production-grade Spring based Applications.'),
('airflow', 'Apache Airflow', 'orchestration', 'Platform to programmatically author, schedule and monitor workflows.');

INSERT INTO technology_alias (tech_id, alias) VALUES
('postgresql', 'postgres'),
('postgresql', 'pg'),
('kubernetes', 'k8s'),
('spring-boot', 'spring'),
('airflow', 'airflow');

INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score) VALUES
('java', 0.1, 0.2, 0.0),
('python', 0.8, 0.9, 0.5),
('postgresql', 0.6, 0.7, 0.2),
('redis', 0.5, 0.5, 0.1),
('kubernetes', 0.9, 0.8, 0.4),
('react', 0.7, 0.7, 0.3),
('kafka', 0.6, 0.6, 0.2),
('terraform', 0.7, 0.8, 0.3),
('spring-boot', 0.5, 0.6, 0.1),
('airflow', 0.8, 0.7, 0.4);

-- Seed taxonomy terms (registry-backed, replaces hard-coded enums for tech-pulse-636)
INSERT INTO taxonomy_term (id, taxonomy_type, term_key, label, description) VALUES
-- Relation types (for tech_adjacency relation_type)
('rel-dep', 'relation', 'depends_on', 'Depends On', 'Technology A depends on B'),
('rel-uses', 'relation', 'used_with', 'Used With', 'Technology A is commonly used with B'),
('rel-alt', 'relation', 'alternative_to', 'Alternative To', 'Technology A is an alternative to B'),
-- Reason codes (for ranking explanations)
('reason-trending', 'reason', 'trending', 'Trending', 'Technology is trending upward'),
('reason-popular', 'reason', 'popular', 'Popular', 'Technology has high popularity'),
('reason-fresh', 'reason', 'fresh', 'Recently Updated', 'Technology has recent activity'),
-- Maturity levels
('mature', 'maturity', 'mature', 'Mature', 'Stable, well-established technology'),
('growth', 'maturity', 'growing', 'Growing', 'Rapidly adoption growth'),
('new', 'maturity', 'new', 'New', 'Recently emerged technology');

-- Seed feature definitions for v1 (versioned contract for tech-pulse-s7x)
INSERT INTO feature_definition (id, feature_set_version, feature_name, feature_order, data_type, owner, description) VALUES
('feat-v1-1', 'v1', 'pagerank', 1, 'float', 'offline_feature', 'PageRank centrality score'),
('feat-v1-2', 'v1', 'bridge_score', 2, 'float', 'offline_feature', 'Graph bridge centrality'),
('feat-v1-3', 'v1', 'community_size', 3, 'int', 'offline_feature', 'Louvain community size'),
('feat-v1-4', 'v1', 'growth_score', 4, 'float', 'recommendation', 'Growth/trend momentum'),
('feat-v1-5', 'v1', 'momentum_score', 5, 'float', 'recommendation', 'Momentum velocity'),
('feat-v1-6', 'v1', 'breakout_score', 6, 'float', 'recommendation', 'Breakout detection'),
('feat-v1-7', 'v1', 'freshness_score', 7, 'float', 'recommendation', 'Recent activity signal'),
('feat-v1-8', 'v1', 'semantic_similarity', 8, 'float', 'recommendation', 'Query embedding similarity');

-- Set active feature set (control-plane pointer)
INSERT INTO active_feature_set (id, feature_set_version) VALUES ('default', 'v1');
