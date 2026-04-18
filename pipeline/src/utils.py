import os
import requests
from pathlib import Path

def download_with_cache(url: str, cache_dir: str = ".cache/downloads") -> bytes:
    """
    Download a file and cache it locally to avoid duplicate downloads.
    
    Args:
        url: The URL to download.
        cache_dir: Local directory to store downloads.
        
    Returns:
        The content of the file as bytes.
    """
    # Create a unique filename based on the URL
    # Simple hash-like name: replace non-alphanumeric with underscores
    filename = "".join(c if c.isalnum() else "_" for c in url)
    cache_path = Path(cache_dir) / filename
    
    if cache_path.exists():
        print(f"  [Cache Hit] Using local file: {cache_path}")
        return cache_path.read_bytes()
    
    print(f"  [Cache Miss] Downloading from {url}...")
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    
    try:
        response = requests.get(url)
        response.raise_for_status()
        content = response.content
        cache_path.write_bytes(content)
        return content
    except Exception as e:
        print(f"  [Error] Failed to download {url}: {e}")
        raise
