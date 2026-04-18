import os
import requests
import hashlib
import json
from pathlib import Path

def download_with_cache(
    url: str,
    cache_dir: str = ".cache/downloads",
    method: str = "GET",
    data: dict = None,
    ttl_hours: float = 0,
    force_refresh: bool = False,
    **kwargs,
) -> bytes:
    """Download/Fetch data and cache it locally to avoid duplicate requests.

    Args:
        url: The URL to request.
        cache_dir: Local directory to store downloads.
        method: HTTP method (GET or POST).
        data: Data to send in the request body (for POST).
        ttl_hours: Cache time-to-live in hours. 0 means no expiry.
        force_refresh: If True, bypass the cache and re-download.
        **kwargs: Additional arguments passed to requests.request (e.g., headers).

    Returns:
        The content of the response as bytes.
    """
    # Create a unique filename based on a hash of the full request identity
    hash_input = f"{method}:{url}:{json.dumps(data, sort_keys=True) if data else ''}"
    request_hash = hashlib.sha256(hash_input.encode()).hexdigest()

    # Short prefix of sanitised URL for human-readability in ls output
    prefix = "".join(c if c.isalnum() else "_" for c in url[:30])
    filename = f"{prefix}_{request_hash}"

    cache_path = Path(cache_dir) / filename

    # --- cache hit logic ---
    if not force_refresh and cache_path.exists():
        if ttl_hours > 0:
            import time

            age_hours = (time.time() - cache_path.stat().st_mtime) / 3600
            if age_hours > ttl_hours:
                print(f"  [Cache Stale] {cache_path} is {age_hours:.1f}h old (TTL={ttl_hours}h)")
            else:
                print(f"  [Cache Hit] {cache_path}")
                return cache_path.read_bytes()
        else:
            print(f"  [Cache Hit] {cache_path}")
            return cache_path.read_bytes()

    # --- cache miss / refresh ---
    display_url = url if len(url) < 100 else f"{url[:97]}..."
    print(f"  [Cache Miss] {method} {display_url}")

    cache_path.parent.mkdir(parents=True, exist_ok=True)

    response = requests.request(method=method, url=url, data=data, timeout=120, **kwargs)
    if response.status_code != 200:
        print(f"  [Error] HTTP {response.status_code}: {response.text[:500]}")
    response.raise_for_status()

    cache_path.write_bytes(response.content)
    return response.content
