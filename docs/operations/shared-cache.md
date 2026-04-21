# Shared durable cache

**Goal**: downloads from the internet (Wikidata SPARQL, HuggingFace datasets,
GitHub Archive, deps.dev, Stack Overflow survey) happen *strictly once per
source*. Every subsequent pipeline run — manual SSH, GitHub Actions runner
job, or K8s pipeline pod — reads from a local cache instead.

## Contract

One host-level directory, one env var, three execution contexts.

```
/var/cache/techpulse/                    owner: tp-worker:tp-worker, mode 2775
├── api/              SPARQL / deps.dev HTTP response cache (~25 MB)
├── downloads/        raw GH Archive + SO Survey downloads (~135 MB)
├── parquet/          mirrored ingest outputs (partial-stage re-runs read from here)
├── huggingface/      HF_HOME — datasets + hub cache (~7.5 GB)
└── uv/               UV package cache
```

| Context | How the cache is wired |
|---|---|
| Manual SSH runs (root or tp-worker) | `scripts/run_pipeline.sh` auto-detects `/var/cache/techpulse` and sets `TECHPULSE_CACHE_ROOT` + `HF_HOME` accordingly. No user action needed. |
| GitHub Actions runner (tp-worker) | `.github/workflows/non-local-integration.yml` sets `TECHPULSE_CACHE_ROOT=/var/cache/techpulse` and `HF_HOME=/var/cache/techpulse/huggingface` at job level. |
| K8s pipeline pod (via admin-service) | `KubernetesJobBackend` adds a `hostPath` volume for `/var/cache/techpulse`, mounts it at `/app/cache`, and sets `TECHPULSE_CACHE_ROOT=/app/cache` + `HF_HOME=/app/cache/huggingface` in the pod env. Pod securityContext `fsGroup=1000` ensures files written by the root-running pod are group-readable by `tp-worker`. |

## One-time host setup (already done on alpha)

```bash
sudo mkdir -p /var/cache/techpulse/{api,downloads,parquet,huggingface,uv}
sudo chown -R tp-worker:tp-worker /var/cache/techpulse
sudo chmod 2775 /var/cache/techpulse          # setgid — group inheritance

# Optional migration from legacy per-user caches:
sudo rsync -a /home/tp-worker/.cache/techpulse/ /var/cache/techpulse/
sudo rsync -a /home/tp-worker/.cache/huggingface/ /var/cache/techpulse/huggingface/
sudo chown -R tp-worker:tp-worker /var/cache/techpulse
```

## Operator tips

- **Force a refresh of one source**: `rm /var/cache/techpulse/api/wikidata/*` (or the specific hash file).
- **See what's cached**: `du -sh /var/cache/techpulse/*`.
- **Cache key layout**: `download_with_cache` hashes `method:url:body_json_sorted` → filename. Changing the SPARQL query text invalidates the cache automatically.
- **Parquet mirror layout**: `parquet/<basename>.parquet` — one flat directory, keyed by parquet filename. The pipeline's `_mirror_to_cache` writes here after every successful step; `_parquet_is_current` reads from here on restart.

## Scale-out escape hatch

`hostPath` ties the cache to one K3s node. Fine for the single-node alpha box.
If alpha ever becomes a multi-node cluster, swap the `hostPath` volume in
`KubernetesJobBackend.java` for a ReadWriteMany PVC (NFS or similar) — the env
var contract stays the same, just the mount changes.
