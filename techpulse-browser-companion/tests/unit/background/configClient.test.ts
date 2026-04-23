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
});
