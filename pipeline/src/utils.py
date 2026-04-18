import os
import requests
import hashlib
from pathlib import Path

def download_with_cache(url: str, cache_dir: str = ".cache/downloads", **kwargs) -> bytes:
    """
    Download a file and cache it locally to avoid duplicate downloads.
    
    Args:
        url: The URL to download.
        cache_dir: Local directory to store downloads.
        **kwargs: Additional arguments passed to requests.get (e.g., headers).
        
    Returns:
        The content of the file as bytes.
    """
    # Create a unique filename based on a hash of the URL
    # This avoids "Filename too long" errors for long query URLs
    url_hash = hashlib.sha256(url.encode()).hexdigest()
    
    # We still keep a small prefix of the sanitized URL for easier debugging
    prefix = "".join(c if c.isalnum() else "_" for c in url[:30])
    filename = f"{prefix}_{url_hash}"
    
    cache_path = Path(cache_dir) / filename
    
    if cache_path.exists():
        print(f"  [Cache Hit] Using local file: {cache_path}")
        return cache_path.read_bytes()
    
    # Note: We print a truncated URL to avoid bloating logs
    display_url = url if len(url) < 100 else f"{url[:97]}..."
    print(f"  [Cache Miss] Downloading from {display_url}")
    
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    
    try:
        # Pass through headers and other kwargs
        response = requests.get(url, **kwargs)
        response.raise_for_status()
        content = response.content
        cache_path.write_bytes(content)
        return content
    except Exception as e:
        print(f"  [Error] Failed to download {url}: {e}")
        raise
