import { describe, expect, it } from 'vitest';
import { mergeConfig } from '../../../src/background/configClient';
import { DEFAULT_BROWSER_CONFIG } from '../../../src/shared/contracts/config';

describe('configClient mergeConfig', () => {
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
    });

    expect(merged.backendBaseUrl).toBe('http://192.168.10.133:30080');
    expect(merged.backendHostPatterns).toEqual(['http://192.168.10.133:30080/*']);
  });
});
