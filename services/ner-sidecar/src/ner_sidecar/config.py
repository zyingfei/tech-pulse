from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="NER_SIDECAR_", case_sensitive=False)

    model_name: str = "urchade/gliner_small-v2.1"
    enabled: bool = True
    catalog_url: str | None = None
    max_input_chars: int = 40_000
    request_timeout_ms: int = 5_000
    model_cache_dir: str = "/data/.cache/gliner"


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
