#!/usr/bin/env python3
"""
LinearScorer distillation trainer — Track C ONNX plumbing validation.

Trains a HistGradientBoostingRegressor to replicate LinearScorer scores,
exports to ONNX, writes feature_schema.json alongside the model artifact,
and registers the model in model_registry_entry with status='shadow'.

This model is intentionally weak — it validates the full pipeline:
  train → ONNX export → model registry → Java OnnxScorer → evaluate

Usage:
  python train_ranker.py --snapshot-ver VERSION [--db-url URL] [--model-id ID]
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import uuid
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import psycopg2

sys.path.insert(0, str(Path(__file__).parent))

from evaluate_ranking import load_entity_features, load_policy_weights, score_entity

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")


def load_feature_order(conn) -> list[str]:
    """Load canonical feature ordering from feature_definition v2."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT feature_name
            FROM feature_definition
            WHERE feature_set_version = (
                SELECT feature_set_version FROM active_feature_set WHERE id = 'default'
            )
            ORDER BY feature_order ASC
            """
        )
        return [row[0] for row in cur.fetchall()]


def build_feature_matrix(
    features: dict[str, dict[str, dict]],
    feature_order: list[str],
) -> tuple[np.ndarray, list[str], list[str]]:
    """Build dense matrix: [values..., confidences...] in feature_order.

    Returns (X, entity_ids, column_names).
    X shape: (n_entities, 2 * len(feature_order))
    """
    entity_ids = sorted(features.keys())
    n_features = len(feature_order)
    n_entities = len(entity_ids)
    X = np.zeros((n_entities, 2 * n_features), dtype=np.float32)

    for i, eid in enumerate(entity_ids):
        feat_map = features[eid]
        for j, fname in enumerate(feature_order):
            feat = feat_map.get(fname)
            if feat:
                X[i, j] = feat["value"]
                X[i, n_features + j] = feat["confidence"]

    column_names = [f for f in feature_order] + [f"{f}_conf" for f in feature_order]
    return X, entity_ids, column_names


def train_and_export(
    X: np.ndarray,
    y: np.ndarray,
    column_names: list[str],
    output_path: Path,
) -> dict:
    """Train HistGradientBoostingRegressor, export to ONNX. Returns metrics dict."""
    from sklearn.ensemble import HistGradientBoostingRegressor
    from skl2onnx import convert_sklearn
    from skl2onnx.common.data_types import FloatTensorType

    model = HistGradientBoostingRegressor(max_iter=100, max_depth=4, random_state=42)
    model.fit(X, y)

    y_pred = model.predict(X)
    residuals = y - y_pred
    ss_res = float(np.sum(residuals ** 2))
    ss_tot = float(np.sum((y - np.mean(y)) ** 2))
    r2 = 1.0 - ss_res / ss_tot if ss_tot > 0 else 0.0
    mse = float(np.mean(residuals ** 2))

    # Correlation with original LinearScorer labels
    if len(y) > 1 and np.std(y) > 0 and np.std(y_pred) > 0:
        correlation = float(np.corrcoef(y, y_pred)[0, 1])
    else:
        correlation = 0.0

    # Export to ONNX
    n_cols = X.shape[1]
    onnx_model = convert_sklearn(
        model,
        initial_types=[("input", FloatTensorType([None, n_cols]))],
        target_opset=15,
    )
    output_path.parent.mkdir(parents=True, exist_ok=True)
    with open(output_path, "wb") as f:
        f.write(onnx_model.SerializeToString())

    # Validate ONNX produces same output
    import onnxruntime as ort

    sess = ort.InferenceSession(str(output_path))
    onnx_input_name = sess.get_inputs()[0].name
    onnx_output_name = sess.get_outputs()[0].name
    onnx_pred = sess.run(None, {onnx_input_name: X})[0].flatten()

    onnx_mse = float(np.mean((y_pred - onnx_pred) ** 2))
    if onnx_mse > 1e-6:
        print(f"[train] WARNING: ONNX vs sklearn MSE = {onnx_mse:.8f} (expected ~0)")

    return {
        "r2": round(r2, 6),
        "mse": round(mse, 6),
        "correlation_vs_linear": round(correlation, 6),
        "onnx_vs_sklearn_mse": round(onnx_mse, 10),
        "n_entities": len(y),
        "n_features": n_cols,
        "onnx_input_name": onnx_input_name,
        "onnx_output_name": onnx_output_name,
    }


def write_feature_schema(
    feature_order: list[str],
    feature_set_version: str,
    onnx_input_name: str,
    onnx_output_name: str,
    output_path: Path,
) -> dict:
    """Write feature_schema.json alongside the model artifact."""
    feature_columns = list(feature_order)  # value columns
    conf_columns = [f"{f}_conf" for f in feature_order]
    all_columns = feature_columns + conf_columns

    schema_hash = hashlib.sha256("|".join(all_columns).encode()).hexdigest()[:16]

    schema = {
        "feature_set_version": feature_set_version,
        "feature_columns": feature_columns,
        "confidence_columns": conf_columns,
        "all_input_columns": all_columns,
        "input_layout": "values_then_confidences",
        "feature_schema_hash": schema_hash,
        "onnx_input_name": onnx_input_name,
        "onnx_output_name": onnx_output_name,
    }

    with open(output_path, "w") as f:
        json.dump(schema, f, indent=2)

    return schema


def register_model(
    conn,
    model_id: str,
    version: str,
    artifact_url: str,
    metrics: dict,
    snapshot_ver: str,
    training_run_id: str,
) -> None:
    """Register model in model_registry_entry with status='shadow'."""
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO model_registry_entry
                (model_id, version, artifact_url, metrics, status,
                 feature_snapshot_ver, training_run_id, alias)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
            ON CONFLICT (model_id) DO UPDATE
                SET version = EXCLUDED.version,
                    artifact_url = EXCLUDED.artifact_url,
                    metrics = EXCLUDED.metrics,
                    status = EXCLUDED.status,
                    feature_snapshot_ver = EXCLUDED.feature_snapshot_ver,
                    training_run_id = EXCLUDED.training_run_id
            """,
            (
                model_id,
                version,
                artifact_url,
                json.dumps(metrics),
                "shadow",
                snapshot_ver,
                training_run_id,
                None,  # alias — distillation models have no alias
            ),
        )
    conn.commit()
    print(f"[train] registered model: {model_id} (status=shadow)")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Train LinearScorer distillation model")
    parser.add_argument("--snapshot-ver", required=True, help="Feature snapshot version")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--model-id", default="linear-distill-v1")
    parser.add_argument("--output-dir", default=str(Path(__file__).resolve().parents[2] / "data" / "models"))
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    output_dir = Path(args.output_dir)
    conn = psycopg2.connect(args.db_url)

    try:
        # Load feature ordering
        feature_order = load_feature_order(conn)
        if not feature_order:
            print("[train] ERROR: no feature definitions found for active feature set")
            return 1
        print(f"[train] feature order ({len(feature_order)} features): {feature_order}")

        # Load entity features
        features = load_entity_features(conn, args.snapshot_ver)
        if not features:
            print(f"[train] ERROR: no entity_feature rows for snapshot_ver={args.snapshot_ver}")
            return 1
        print(f"[train] loaded features for {len(features)} entities")

        # Load policy weights for pseudo-labels
        weights, policy_version = load_policy_weights(conn, None, None)
        print(f"[train] using policy={policy_version} for pseudo-labels")

        # Build feature matrix
        X, entity_ids, column_names = build_feature_matrix(features, feature_order)
        print(f"[train] feature matrix: {X.shape}")

        # Generate pseudo-labels from LinearScorer
        y = np.array(
            [score_entity(features[eid], weights) for eid in entity_ids],
            dtype=np.float32,
        )
        print(f"[train] label stats: min={y.min():.4f}, max={y.max():.4f}, mean={y.mean():.4f}")

        if y.max() == 0:
            print("[train] WARNING: all labels are zero — model will be trivial")

        if args.dry_run:
            print("[train] dry-run: would train and export, skipping")
            return 0

        # Train and export
        onnx_path = output_dir / f"{args.model_id}.onnx"
        metrics = train_and_export(X, y, column_names, onnx_path)
        print(f"[train] exported ONNX model: {onnx_path}")
        print(f"[train] metrics: {json.dumps(metrics, indent=2)}")

        # Write feature schema
        schema_path = output_dir / f"{args.model_id}.schema.json"
        schema = write_feature_schema(
            feature_order,
            "v2",
            metrics["onnx_input_name"],
            metrics["onnx_output_name"],
            schema_path,
        )
        print(f"[train] wrote feature schema: {schema_path}")
        print(f"[train] schema hash: {schema['feature_schema_hash']}")

        # Validate ONNX correlation
        if metrics["correlation_vs_linear"] < 0.99:
            print(
                f"[train] WARNING: low correlation vs LinearScorer: "
                f"{metrics['correlation_vs_linear']:.4f} (expected > 0.99)"
            )

        # Register model
        training_run_id = f"run-{uuid.uuid4().hex[:12]}"
        version = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        register_model(
            conn,
            model_id=args.model_id,
            version=version,
            artifact_url=f"file://{onnx_path.resolve()}",
            metrics=metrics,
            snapshot_ver=args.snapshot_ver,
            training_run_id=training_run_id,
        )

        return 0

    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())
