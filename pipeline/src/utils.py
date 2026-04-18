import os
import requests
import hashlib
import json
from pathlib import Path

def download_with_cache(url: str, cache_dir: str = ".cache/downloads", method: str = "GET", data: dict = None, **kwargs) -> bytes:
    """
    Download/Fetch data and cache it locally to avoid duplicate requests.
    
    Args:
        url: The URL to request.
        cache_dir: Local directory to store downloads.
        method: HTTP method (GET or POST).
        data: Data to send in the request body (for POST).
        **kwargs: Additional arguments passed to requests.request (e.g., headers).
        
    Returns:
        The content of the response as bytes.
    """
    # Create a unique filename based on a hash of the request (URL + Method + Data)
    # This avoids "Filename too long" errors and ensures unique queries are cached separately.
    hash_input = f"{method}:{url}:{json.dumps(data, sort_keys=True)}"
    request_hash = hashlib.sha256(hash_input.encode()).hexdigest()
    
    # We still keep a small prefix of the sanitized URL for easier debugging
    prefix = "".join(c if c.isalnum() else "_" for c in url[:30])
    filename = f"{prefix}_{request_hash}"
    
    cache_path = Path(cache_dir) / filename
    
    if cache_path.exists():
        print(f"  [Cache Hit] Using local file: {cache_path}")
        return cache_path.read_bytes()
    
    # Truncate for log display
    display_url = url if len(url) < 100 else f"{url[:97]}..."
    print(f"  [Cache Miss] {method} {display_url}")
    
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    
    try:
        # standard requests.request call
        response = requests.request(method=method, url=url, data=data, **kwargs)
        if response.status_code != 200:
            print(f"  [Error] Request failed with status {response.status_code}")
            print(f"  [Error] Response text: {response.text[:500]}")
            response.raise_for_status()
            
        content = response.content
        cache_path.write_bytes(content)
        return content
    except Exception as e:
        print(f"  [Error] Failed to fetch {url}: {e}")
        raise
