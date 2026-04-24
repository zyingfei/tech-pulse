import type { BrowserConfig } from '../shared/contracts/config';
import type { ExtractionDefaults } from '../shared/contracts/config';
import type { BrowserConfigResponse } from '../shared/contracts/config';
import { createStorageProvider } from '../shared/storage/extensionStorage';
import { toApiConfig } from '../shared/utils/configHelpers';

interface CachedConfig {
  config: BrowserConfig;
  fetchedAt: number;
}

export interface ConfigClient {
  getConfig(): Promise<BrowserConfig>;
  refreshConfig(): Promise<BrowserConfig>;
  getExtractionDefaults(): Promise<ExtractionDefaults>;
}

const CONFIG_CACHE_KEY = 'techpulse_config_cache';
const CONFIG_TTL_MS = 60 * 60 * 1000;

export const mergeConfig = (
  runtime: BrowserConfig,
  cached?: Partial<BrowserConfig> | null,
): BrowserConfig => ({
  ...runtime,
  ...cached,
  backendBaseUrl:
    typeof cached?.backendBaseUrl === 'string' && cached.backendBaseUrl.trim().length > 0
      ? cached.backendBaseUrl
      : runtime.backendBaseUrl,
  backendHostPatterns: cached?.backendHostPatterns?.length
    ? cached.backendHostPatterns
    : runtime.backendHostPatterns,
  extractionDefaults: {
    ...runtime.extractionDefaults,
    ...cached?.extractionDefaults,
  },
  pageShape: {
    ...runtime.pageShape,
    ...cached?.pageShape,
  },
  grouping: {
    ...runtime.grouping,
    ...cached?.grouping,
  },
  sanityFilter: {
    ...runtime.sanityFilter,
    ...cached?.sanityFilter,
  },
  userExcludedDomains: cached?.userExcludedDomains ?? runtime.userExcludedDomains,
  features: {
    ...runtime.features,
    ...cached?.features,
  },
});

export const createConfigClient = (): ConfigClient => {
  const storage = createStorageProvider(chrome.storage.local);
  const now = () => Date.now();

  const readCache = async (): Promise<CachedConfig | null> => {
    const value = await storage.get<Record<string, CachedConfig | null>>({
      [CONFIG_CACHE_KEY]: null,
    });
    const cached = value?.[CONFIG_CACHE_KEY];
    if (!cached || typeof cached !== 'object') {
      return null;
    }
    if (!cached.config?.backendBaseUrl || !cached.fetchedAt) {
      return null;
    }
    return cached;
  };

  const persistConfig = async (config: BrowserConfig) => {
    await storage.set({
      [CONFIG_CACHE_KEY]: {
        config,
        fetchedAt: now(),
      },
    });
  };

  const refreshConfig = async (): Promise<BrowserConfig> => {
    const runtimeConfig = toApiConfig();
    try {
      const response = await fetch(`${runtimeConfig.backendBaseUrl}/api/browser/config`, {
        method: 'GET',
        credentials: 'include',
        headers: {
          accept: 'application/json',
          'content-type': 'application/json',
        },
      });
      if (!response.ok) {
        const fallback = mergeConfig(runtimeConfig);
        await persistConfig(fallback);
        return fallback;
      }
      const remote = (await response.json()) as BrowserConfigResponse;
      const merged = mergeConfig(runtimeConfig, remote);
      await persistConfig(merged);
      return merged;
    } catch {
      const fallback = mergeConfig(runtimeConfig);
      await persistConfig(fallback);
      return fallback;
    }
  };

  const getConfig = async (): Promise<BrowserConfig> => {
    const cached = await readCache();
    if (cached && now() - cached.fetchedAt < CONFIG_TTL_MS) {
      return mergeConfig(toApiConfig(), cached.config);
    }
    return refreshConfig();
  };

  return {
    getConfig,
    refreshConfig,
    getExtractionDefaults: async () => {
      const config = await getConfig();
      return config.extractionDefaults;
    },
  };
};
