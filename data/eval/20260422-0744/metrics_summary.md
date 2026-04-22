# Eval metrics

- eval_dir: `../data/eval/20260422-0744`
- rows: 4446
- queries × scorers: 240

## Per (split, scorer)

| split | scorer | n | NDCG@5 | MRR | Recall@10 | Precision@5 | Neg-leak |
|---|---|---|---|---|---|---|---|
| test | active | 16 | 0.027 | 0.096 | 0.162 | 0.037 | 0.000 |
| test | baseline-linear | 16 | 0.027 | 0.096 | 0.162 | 0.037 | 0.000 |
| test | shadow | 16 | 0.030 | 0.084 | 0.131 | 0.050 | 0.000 |
| train | active | 48 | 0.014 | 0.077 | 0.163 | 0.021 | 0.000 |
| train | baseline-linear | 48 | 0.014 | 0.077 | 0.163 | 0.021 | 0.000 |
| train | shadow | 48 | 0.033 | 0.059 | 0.073 | 0.029 | 0.021 |
| val | active | 16 | 0.021 | 0.099 | 0.206 | 0.025 | 0.000 |
| val | baseline-linear | 16 | 0.021 | 0.099 | 0.206 | 0.025 | 0.000 |
| val | shadow | 16 | 0.000 | 0.041 | 0.067 | 0.000 | 0.000 |

## Anti-cheating reminder

- Train/val metrics are for iteration; re-running after tuning is fine.
- **Test metrics should only be looked at once, at the end of a PR cycle.**
- If you tuned hyperparameters based on test-split results, those results
  are no longer a valid held-out benchmark.
- Test fingerprint locked in `docs/eval/TEST_FINGERPRINT.txt`.
