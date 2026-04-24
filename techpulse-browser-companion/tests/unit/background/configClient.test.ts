import { afterEach, describe, expect, it, vi } from 'vitest';
import { createConfigClient, mergeConfig } from '../../../src/background/configClient';
import { DEFAULT_BROWSER_CONFIG } from '../../../src/shared/contracts/config';
import {
  resolveBackendBaseUrl,
  toApiConfig,
} from '../../../src/shared/utils/configHelpers';
import { createChromeMock } from '../../setup';

describe('configClient mergeConfig', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
  });

  it('keeps the runtime backend base URL when the remote config returns null', () => {
    const runtime = {
      ...DEFAULT_BROWSER_CONFIG,
      backendBaseUrl: 'http://192.168.10.133:30080',
      backendHostPatterns: ['http://192.168.10.133:30080/*'],
    };

    const merged = mergeConfig(runtime, {
      backendBaseUrl: null as unknown as string,
      backendHostPatterns: null as unknown as string[],
      userExcludedDomains: [],
      extractionDefaults: {
        visibleTextMaxChars: 40_000,
        selectedTextMaxChars: 5_000,
        headingsMaxCount: 50,
        linksMaxCount: 100,
      },
      pageShape: {
        articleLengthMin: 1_000,
        articleLengthCoherent: 200,
        minLinksForIndex: 30,
        maxTextPerLinkRatio: 60,
      },
      grouping: {
        maxAnchors: 3,
        anchorScoreFloor: 0.5,
        groupedByDefault: false,
      },
      sanityFilter: {
        enabled: true,
        minTopEntityScore: 0.4,
        minResultDiversity: 2,
      },
      features: {
        debug: false,
        pageShapeGuard: true,
        groupedTab: true,
        sanityFilter: true,
      },
    });

    expect(merged.backendBaseUrl).toBe('http://192.168.10.133:30080');
    expect(merged.backendHostPatterns).toEqual(['http://192.168.10.133:30080/*']);
    expect(merged.features.groupedTab).toBe(true);
  });

  it('lets browser config response backendBaseUrl override the bundled alpha default', () => {
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_BUILD_TARGET', 'alpha');
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE', 'https://alpha.techpulse.example');

    const runtime = toApiConfig();
    const merged = mergeConfig(runtime, {
      backendBaseUrl: 'https://alpha-gateway.techpulse.example',
      backendHostPatterns: ['https://alpha-gateway.techpulse.example/*'],
    });

    expect(runtime.backendBaseUrl).toBe('https://alpha.techpulse.example');
    expect(merged.backendBaseUrl).toBe('https://alpha-gateway.techpulse.example');
    expect(merged.backendHostPatterns).toEqual(['https://alpha-gateway.techpulse.example/*']);
  });

  it('uses the alpha backend default when the alpha build target has no explicit backend base', () => {
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_BUILD_TARGET', 'alpha');
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE', 'https://alpha.techpulse.internal');

    expect(resolveBackendBaseUrl()).toBe('https://alpha.techpulse.internal');
  });

  it('includes Cloudflare Access cookies when bootstrapping browser config', async () => {
    vi.stubGlobal('chrome', createChromeMock());
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_BACKEND_BASE', 'https://alpha.techpulse.example');
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          backendBaseUrl: 'https://alpha.techpulse.example',
          backendHostPatterns: ['https://alpha.techpulse.example/*'],
        }),
      })),
    );

    const client = createConfigClient();
    await client.refreshConfig();

    expect(fetch).toHaveBeenCalledWith(
      'https://alpha.techpulse.example/api/browser/config',
      expect.objectContaining({
        credentials: 'include',
      }),
    );
  });
});
