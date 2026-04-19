#!/usr/bin/env python3
"""Load resolved canonical entities from Parquet into PostgreSQL."""

import os
import sys
import argparse
from pathlib import Path
import polars as pl
import psycopg2
from psycopg2.extras import execute_values

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"
SQL_DIR = ROOT_DIR / "services/entity-catalog/src/main/resources/db/migration"

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")

def load_schema(conn):
    """Execute the baseline migration script if the tech_id/technology table doesn't exist."""
    with conn.cursor() as cur:
        cur.execute("SELECT EXISTS (SELECT FROM information_schema.tables WHERE table_name = 'technology');")
        if cur.fetchone()[0]:
            print("[load] technology table already exists, skipping baseline schema.")
            return

        baseline_sql = SQL_DIR / "V1__Baseline_Schema.sql"
        print(f"[load] applying baseline schema from {baseline_sql.name}")
        with open(baseline_sql, 'r') as f:
            sql = f.read()
            # Split by semicolon to handle basic multi-statement execution if needed, 
            # though psycopg2 can handle the whole block.
            cur.execute(sql)
        conn.commit()

def load_data(conn, snapshot_path, alias_path):
    """Load canonical entities and aliases into Postgres."""
    print(f"[load] loading entities from {snapshot_path}")
    df_tech = pl.read_parquet(snapshot_path)
    
    # Schema mapping: entity_id (parquet) -> id (postgres)
    # canonical_name -> name
    # We'll use the parquet data to populate the 'technology' table.
    tech_records = df_tech.select([
        pl.col("entity_id").alias("id"),
        pl.col("display_name").alias("name"),
        pl.col("description")
    ]).to_dicts()

    with conn.cursor() as cur:
        print(f"[load] inserting {len(tech_records)} technologies")
        execute_values(cur,
            "INSERT INTO technology (id, name, description) VALUES %s ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, description = EXCLUDED.description",
            [(r['id'], r['name'], r['description']) for r in tech_records]
        )
        
        # Load Aliases
        print(f"[load] loading aliases from {alias_path}")
        df_alias = pl.read_parquet(alias_path)
        alias_records = df_alias.select([
            pl.col("entity_id").alias("tech_id"),
            pl.col("alias")
        ]).to_dicts()
        
        print(f"[load] inserting {len(alias_records)} technology aliases")
        execute_values(cur,
            "INSERT INTO technology_alias (tech_id, alias) VALUES %s ON CONFLICT (tech_id, alias) DO NOTHING",
            [(r['tech_id'], r['alias']) for r in alias_records]
        )
        
        conn.commit()

def main():
    parser = argparse.ArgumentParser(description="Load tech pulse data into Postgres")
    parser.add_argument("--snapshot", default=str(DATA_DIR / "entity_snapshot.parquet"))
    parser.add_argument("--aliases", default=str(DATA_DIR / "entity_aliases.parquet"))
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    args = parser.parse_args()

    try:
        conn = psycopg2.connect(args.db_url)
        load_schema(conn)
        load_data(conn, args.snapshot, args.aliases)
        print("[success] data loading complete.")
    except Exception as e:
        print(f"[error] failed to load data: {e}", file=sys.stderr)
        sys.exit(1)
    finally:
        if 'conn' in locals() and conn:
            conn.close()

if __name__ == "__main__":
    main()
