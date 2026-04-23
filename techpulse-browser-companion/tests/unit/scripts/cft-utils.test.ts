// @vitest-environment node

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import os from 'node:os';
import path from 'node:path';

const browsersMock = vi.hoisted(() => {
  const state = {
    installed: [] as Array<{
      browser: string;
      platform: string;
      buildId: string;
    }>,
  };

  return {
    state,
    Browser: {
      CHROME: 'chrome',
    },
    computeExecutablePath: vi.fn(({ cacheDir, browser, platform, buildId }) =>
      path.join(cacheDir, browser, platform, buildId, 'chrome'),
    ),
    detectBrowserPlatform: vi.fn(() => 'mac_arm'),
    getInstalledBrowsers: vi.fn(async () => [...state.installed]),
    install: vi.fn(async ({ browser, platform, buildId }) => {
      await new Promise((resolve) => {
        setTimeout(resolve, 50);
      });
      state.installed.push({ browser, platform, buildId });
    }),
    resolveBuildId: vi.fn(async (_browser, _platform, requestedBuildId) => requestedBuildId),
  };
});

vi.mock('@puppeteer/browsers', () => browsersMock);

describe('ensureChromeForTestingInstalled', () => {
  beforeEach(() => {
    browsersMock.state.installed.length = 0;
    vi.clearAllMocks();
  });

  afterEach(async () => {
    vi.resetModules();
  });

  it('serializes concurrent installs through a cache lock', async () => {
    const { ensureChromeForTestingInstalled } = await import('../../../scripts/cft-utils.mjs');
    const projectRoot = await fsMkdtemp();

    const [first, second] = await Promise.all([
      ensureChromeForTestingInstalled({ projectRoot, requestedBuildId: 'stable' }),
      ensureChromeForTestingInstalled({ projectRoot, requestedBuildId: 'stable' }),
    ]);

    expect(browsersMock.install).toHaveBeenCalledTimes(1);
    expect(first.executablePath).toBe(second.executablePath);
    expect(browsersMock.getInstalledBrowsers).toHaveBeenCalled();
  });
});

const fsMkdtemp = async () => {
  const fs = await import('node:fs/promises');
  return await fs.mkdtemp(path.join(os.tmpdir(), 'tp-cft-'));
};
