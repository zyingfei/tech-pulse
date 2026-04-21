"""
Shared ranking evaluation primitives.

Used by evaluate_ranking.py (snapshot health), evaluate_shadow.py (model comparison),
and promote_model.py (champion/challenger gates). Keeps metric logic in one place.
"""

from __future__ import annotations

import math


def score_linear(features: dict[str, dict], weights: dict[str, float]) -> float:
    """Per-feature confidence gating: contribution = value * weight * confidence."""
    score = 0.0
    for feat_name, weight in weights.items():
        feat = features.get(feat_name)
        if feat:
            score += feat["value"] * weight * feat["confidence"]
    return score


def score_onnx_batch(
    features_by_entity: dict[str, dict[str, dict]],
    entity_ids: list[str],
    feature_schema: dict,
    model_path: str,
) -> dict[str, float]:
    """Score entities using an ONNX model. Returns {entity_id: score}.

    Requires onnxruntime (optional dependency from pipeline[ml]).
    """
    import numpy as np
    import onnxruntime as ort

    feature_columns = feature_schema["feature_columns"]
    n_cols = len(feature_columns)
    n_entities = len(entity_ids)

    # Build dense matrix matching the schema's column order
    X = np.zeros((n_entities, n_cols), dtype=np.float32)
    n_features = n_cols // 2  # first half = values, second half = confidences

    for i, eid in enumerate(entity_ids):
        feat_map = features_by_entity.get(eid, {})
        for j in range(n_features):
            col_name = feature_columns[j]
            feat = feat_map.get(col_name)
            if feat:
                X[i, j] = feat["value"]
                X[i, n_features + j] = feat["confidence"]

    input_name = feature_schema.get("onnx_input_name", "input")
    sess = ort.InferenceSession(model_path)
    # Discover actual input name from session
    actual_input = sess.get_inputs()[0].name
    outputs = sess.run(None, {actual_input: X})

    scores_array = outputs[0].flatten()
    return {eid: float(scores_array[i]) for i, eid in enumerate(entity_ids)}


def compute_ndcg(predicted_scores: list[float], true_scores: list[float], k: int) -> float:
    """Compute NDCG@k given predicted and true scores (aligned by entity order).

    Both lists must have the same length and correspond to the same entities.
    """
    if not predicted_scores or k <= 0:
        return 0.0

    n = len(predicted_scores)
    # Sort indices by predicted score descending
    pred_order = sorted(range(n), key=lambda i: predicted_scores[i], reverse=True)
    # Sort indices by true score descending
    true_order = sorted(range(n), key=lambda i: true_scores[i], reverse=True)

    # DCG of predicted ranking
    dcg = 0.0
    for rank, idx in enumerate(pred_order[:k]):
        dcg += true_scores[idx] / math.log2(rank + 2)

    # Ideal DCG
    idcg = 0.0
    for rank, idx in enumerate(true_order[:k]):
        idcg += true_scores[idx] / math.log2(rank + 2)

    return dcg / idcg if idcg > 0 else 0.0


def compute_recall_at_k(predicted_ids: list[str], true_ids: list[str], k: int) -> float:
    """Fraction of true top-k IDs that appear in predicted top-k."""
    if not true_ids or k <= 0:
        return 0.0
    pred_set = set(predicted_ids[:k])
    true_set = set(true_ids[:k])
    if not true_set:
        return 0.0
    return len(pred_set & true_set) / len(true_set)


def compute_top_k_jaccard(ids_a: list[str], ids_b: list[str], k: int) -> float:
    """Jaccard similarity of top-k sets."""
    set_a = set(ids_a[:k])
    set_b = set(ids_b[:k])
    union = set_a | set_b
    if not union:
        return 1.0
    return len(set_a & set_b) / len(union)


def compute_spearman(scores_a: list[float], scores_b: list[float]) -> float:
    """Spearman rank correlation between two score lists (same length, same entity order)."""
    n = len(scores_a)
    if n < 2:
        return 0.0

    def _ranks(vals: list[float]) -> list[float]:
        indexed = sorted(enumerate(vals), key=lambda x: x[1], reverse=True)
        ranks = [0.0] * n
        for rank, (idx, _) in enumerate(indexed):
            ranks[idx] = float(rank + 1)
        return ranks

    rank_a = _ranks(scores_a)
    rank_b = _ranks(scores_b)

    d_sq = sum((ra - rb) ** 2 for ra, rb in zip(rank_a, rank_b))
    return 1.0 - (6.0 * d_sq) / (n * (n * n - 1))
