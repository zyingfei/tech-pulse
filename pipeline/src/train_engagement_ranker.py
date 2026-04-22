#!/usr/bin/env python3
"""
Train an engagement ranker using LightGBM (Track A).

Uses time-split labels from build_training_labels.py to train a model that
predicts future engagement growth from current features. Exports to ONNX
for serving via OnnxScorer in the recommendation service.

Phase 2b: trained on the LATEST feature snapshot (not historical snapshots).
This means features and labels overlap in time — the model is useful for
shadow evaluation but NOT safe to promote to production. It is registered
with alias='experimental-leakage-prone' and safe_for_champion=false.

Phase 2c (future): when historical feature snapshots are available, models
trained on point-in-time features can be promoted.

Usage:
  python train_engagement_ranker.py --snapshot-ver VERSION [options]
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

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
ROOT_DIR = Path(__file__).resolve().parents[2]


def resolve_latest_snapshot(conn) -> str:
    """Return the most recently created feature_snapshot version."""
    with conn.cursor() as cur:
        cur.execute("SELECT version FROM feature_snapshot ORDER BY created_at DESC LIMIT 1")
        row = cur.fetchone()
    if not row:
        raise RuntimeError("No feature_snapshot found — run feature jobs first")
    return row[0]


def load_dataset(dataset_path: Path) -> tuple[np.ndarray, np.ndarray, list[str], list[str]]:
    """Load labeled dataset from npz file."""
    data = np.load(dataset_path, allow_pickle=True)
    X = data["X"]
    y = data["y"]
    entity_ids = data["entity_ids"].tolist()
    column_names = data["column_names"].tolist()
    return X, y, entity_ids, column_names


def train_lightgbm(
    X: np.ndarray,
    y: np.ndarray,
    column_names: list[str],
) -> tuple:
    """Train a LightGBM regressor. Returns (model, metrics)."""
    import lightgbm as lgb
    from sklearn.model_selection import train_test_split

    # 80/20 split for validation
    X_train, X_val, y_train, y_val = train_test_split(
        X, y, test_size=0.2, random_state=42
    )

    params = {
        "objective": "regression",
        "metric": "rmse",
        "num_leaves": 31,
        "learning_rate": 0.05,
        "feature_fraction": 0.8,
        "bagging_fraction": 0.8,
        "bagging_freq": 5,
        "verbose": -1,
        "seed": 42,
    }

    train_data = lgb.Dataset(X_train, label=y_train, feature_name=column_names)
    val_data = lgb.Dataset(X_val, label=y_val, feature_name=column_names, reference=train_data)

    callbacks = [lgb.log_evaluation(50), lgb.early_stopping(20)]

    model = lgb.train(
        params,
        train_data,
        num_boost_round=300,
        valid_sets=[val_data],
        callbacks=callbacks,
    )

    # Compute metrics
    y_pred_val = model.predict(X_val)
    y_pred_train = model.predict(X_train)

    val_rmse = float(np.sqrt(np.mean((y_val - y_pred_val) ** 2)))
    train_rmse = float(np.sqrt(np.mean((y_train - y_pred_train) ** 2)))

    # Spearman correlation on validation set
    from scipy.stats import spearmanr
    spearman_val, _ = spearmanr(y_val, y_pred_val)

    # Feature importance
    importance = model.feature_importance(importance_type="gain")
    feat_importance = sorted(
        zip(column_names, importance.tolist()),
        key=lambda x: x[1],
        reverse=True,
    )

    # json.dumps(NaN) emits the literal "NaN" token which PostgreSQL's jsonb
    # parser rejects ("invalid input syntax for type json"). That happens when
    # the dataset has zero variance (e.g. all labels are 0 because engagement
    # data hasn't accrued yet), making spearmanr return NaN. Convert NaN / ±Inf
    # to None so the row still lands and the metrics blob stays spec-valid.
    def _safe(x: float) -> float | None:
        return None if (x is None or x != x or x in (float("inf"), float("-inf"))) else round(float(x), 6)

    metrics = {
        "train_rmse": _safe(train_rmse),
        "val_rmse": _safe(val_rmse),
        "spearman_val": _safe(spearman_val),
        "n_train": len(X_train),
        "n_val": len(X_val),
        "n_features": X.shape[1],
        "best_iteration": model.best_iteration if model.best_iteration is not None else None,
        "top_features": [
            {"name": name, "gain": round(float(gain), 2)}
            for name, gain in feat_importance[:10]
        ],
    }

    return model, metrics


def export_onnx(
    model,
    n_features: int,
    output_path: Path,
) -> tuple[str, str]:
    """Export LightGBM model to ONNX. Returns (input_name, output_name)."""
    import onnxmltools
    from onnxmltools.convert.lightgbm.operator_converters.LightGbm import convert_lightgbm  # noqa: F401
    import onnxruntime as ort
    from onnxconverter_common import FloatTensorType

    initial_type = [("input", FloatTensorType([None, n_features]))]

    onnx_model = onnxmltools.convert_lightgbm(
        model,
        initial_types=initial_type,
        target_opset=15,
    )

    output_path.parent.mkdir(parents=True, exist_ok=True)
    onnxmltools.utils.save_model(onnx_model, str(output_path))

    # Discover actual ONNX names
    sess = ort.InferenceSession(str(output_path))
    input_name = sess.get_inputs()[0].name
    output_name = sess.get_outputs()[0].name

    # Validate ONNX output matches LightGBM predictions
    test_input = np.zeros((1, n_features), dtype=np.float32)
    lgb_pred = model.predict(test_input)
    onnx_pred = sess.run(None, {input_name: test_input})[0].flatten()
    pred_diff = abs(float(lgb_pred[0]) - float(onnx_pred[0]))
    if pred_diff > 1e-4:
        print(f"[train] WARNING: ONNX prediction differs from LightGBM by {pred_diff:.6f}")

    return input_name, output_name


def write_feature_schema(
    feature_order: list[str],
    feature_set_version: str,
    onnx_input_name: str,
    onnx_output_name: str,
    output_path: Path,
) -> dict:
    """Write feature_schema.json alongside the ONNX model."""
    feature_columns = list(feature_order)
    conf_columns = [f"{f}_conf" for f in feature_order]
    all_columns = feature_columns + conf_columns

    schema_hash = hashlib.sha256(
        json.dumps(all_columns, sort_keys=False).encode()
    ).hexdigest()[:16]

    schema = {
        "feature_set_version": feature_set_version,
        "feature_columns": feature_columns,
        "confidence_columns": conf_columns,
        "all_input_columns": all_columns,
        "input_layout": "values_then_confidences",
        "feature_schema_hash": schema_hash,
        "onnx_input_name": onnx_input_name,
        "onnx_output_name": onnx_output_name,
        "model_type": "lightgbm",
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
    safe_for_champion: bool,
) -> None:
    """Register model in model_registry_entry."""
    status = "shadow"
    alias = None if safe_for_champion else "experimental-leakage-prone"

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
                    training_run_id = EXCLUDED.training_run_id,
                    alias = EXCLUDED.alias
            """,
            (
                model_id,
                version,
                artifact_url,
                json.dumps(metrics),
                status,
                snapshot_ver,
                training_run_id,
                alias,
            ),
        )
    conn.commit()
    print(f"[train] registered model: {model_id} (status={status}, alias={alias})")


def load_feature_order(conn) -> list[str]:
    """Load canonical feature ordering from active feature_definition."""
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


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Train LightGBM engagement ranker")
    parser.add_argument("--snapshot-ver", default=None, help="Feature snapshot version (default: latest)")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--model-id", default="engagement-lgbm-v1")
    parser.add_argument(
        "--output-dir",
        default=str(ROOT_DIR / "data" / "models"),
    )
    parser.add_argument(
        "--dataset", default=None,
        help="Path to labeled dataset (.npz). Default: data/training/labels_{snapshot_ver}.npz",
    )
    parser.add_argument(
        "--safe-for-champion", action="store_true",
        help="Mark model as safe for promotion (only for historical-feature training)",
    )
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    snapshot_ver = args.snapshot_ver
    if not snapshot_ver:
        conn = psycopg2.connect(args.db_url)
        try:
            snapshot_ver = resolve_latest_snapshot(conn)
            print(f"[train] resolved latest snapshot: {snapshot_ver}")
        finally:
            conn.close()

    output_dir = Path(args.output_dir)

    # Load dataset
    if args.dataset:
        dataset_path = Path(args.dataset)
    else:
        dataset_path = ROOT_DIR / "data" / "training" / f"labels_{snapshot_ver}.npz"

    if not dataset_path.exists():
        print(f"[train] ERROR: dataset not found: {dataset_path}")
        print("  Run build_training_labels.py first.")
        return 1

    X, y, entity_ids, column_names = load_dataset(dataset_path)
    print(f"[train] loaded dataset: {X.shape[0]} entities, {X.shape[1]} features")
    print(f"[train] label stats: min={y.min():.4f}, max={y.max():.4f}, "
          f"mean={y.mean():.4f}, nonzero={np.count_nonzero(y)}")

    if len(entity_ids) < 50:
        print("[train] WARNING: very small dataset — model quality will be poor")

    # Cold-start guard: if labels have zero variance there is literally
    # nothing for LightGBM to learn — it will export a constant-zero ONNX
    # graph and the recommendation service will happily serve it as a
    # "shadow" model. That turned into an end-user-visible bug (users see
    # 10× "score 0.000" under the Shadow tab). Refuse to register a model
    # trained on degenerate labels; the pipeline stage still exits 0 so
    # homelab_full runs stay green, but model_registry_entry doesn't gain
    # a poisoned row. A future retrain with real engagement data will
    # register a meaningful model and the UI's Shadow toggle will
    # naturally re-enable (see App.tsx — gates on availableScorers).
    nonzero = int(np.count_nonzero(y))
    if nonzero == 0:
        print(
            "[train] ABORT: labels have zero nonzero entries "
            f"(dataset={X.shape[0]}x{X.shape[1]}). "
            "A model trained on all-zero labels predicts zero for every "
            "input and is useless as a shadow scorer; skipping registry "
            "write. Run again once real user_event data accumulates, or "
            "enable pseudo-label bootstrap (tracked in beads)."
        )
        return 0

    if args.dry_run:
        print("[train] dry-run: would train LightGBM model, skipping")
        return 0

    # Train
    print("[train] training LightGBM regressor ...")
    model, metrics = train_lightgbm(X, y, column_names)
    # Metrics can be None on cold-start (zero-variance labels → NaN sanitized
    # to None in train_lightgbm). Use format-spec-less interpolation.
    _vrm = metrics["val_rmse"]
    _sp = metrics["spearman_val"]
    print(
        f"[train] metrics: val_rmse={'n/a' if _vrm is None else f'{_vrm:.6f}'}, "
        f"spearman={'n/a' if _sp is None else f'{_sp:.4f}'}"
    )

    # Export ONNX
    onnx_path = output_dir / f"{args.model_id}.onnx"
    input_name, output_name = export_onnx(model, X.shape[1], onnx_path)
    print(f"[train] exported ONNX: {onnx_path}")

    metrics["onnx_input_name"] = input_name
    metrics["onnx_output_name"] = output_name

    # Write feature schema
    conn = psycopg2.connect(args.db_url)
    try:
        feature_order = load_feature_order(conn)
        schema_path = output_dir / f"{args.model_id}.schema.json"
        schema = write_feature_schema(
            feature_order, "v2", input_name, output_name, schema_path,
        )
        print(f"[train] wrote schema: {schema_path} (hash={schema['feature_schema_hash']})")

        # Register
        training_run_id = f"run-{uuid.uuid4().hex[:12]}"
        version = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")

        safe = args.safe_for_champion
        if not safe:
            print("[train] NOTE: model registered as leakage-prone (not safe for champion)")
            print("  Train on historical feature snapshots to enable promotion.")

        register_model(
            conn,
            model_id=args.model_id,
            version=version,
            artifact_url=f"file://{onnx_path.resolve()}",
            metrics=metrics,
            snapshot_ver=snapshot_ver,
            training_run_id=training_run_id,
            safe_for_champion=safe,
        )

        # Print feature importance
        print("\n[train] Top-10 feature importance (gain):")
        for i, feat in enumerate(metrics["top_features"], 1):
            print(f"  {i:2d}. {feat['name']:<25} gain={feat['gain']:.1f}")

        return 0

    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())
