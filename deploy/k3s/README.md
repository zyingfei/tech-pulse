# K3s Deployment Notes

The manifests in this directory assume runtime secrets are created out of band.
Do not commit live secret values.

## Required Secrets

Create a Meilisearch master key secret before applying the stack:

```bash
kubectl -n techpulse create secret generic meilisearch-secrets \
  --from-literal=master-key="<ROTATED_MEILI_MASTER_KEY>"
```

The same `meilisearch-secrets/master-key` value is consumed by:

- `meilisearch`
- `gateway`
- `pipeline`
- admin-created pipeline jobs

The key should be rotated before any previously private alpha repository is made
public. If the Meilisearch data directory was initialized with an old key,
recreate or migrate the data store as part of the rotation.

Optional pipeline credentials belong in `pipeline-secrets`, for example:

```bash
kubectl -n techpulse create secret generic pipeline-secrets \
  --from-literal=hf-token="<HF_TOKEN>"
```
