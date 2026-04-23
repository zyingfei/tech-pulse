import { access } from 'node:fs/promises';
import path from 'node:path';
import {
  Browser,
  computeExecutablePath,
  detectBrowserPlatform,
  getInstalledBrowsers,
  install,
  resolveBuildId,
} from '@puppeteer/browsers';

const DEFAULT_BUILD_ID = 'stable';

export const getChromeForTestingCacheDir = (projectRoot) =>
  path.resolve(projectRoot, '.cache/chrome-for-testing');

export const ensureChromeForTestingInstalled = async ({
  projectRoot,
  requestedBuildId = DEFAULT_BUILD_ID,
}) => {
  const overriddenExecutablePath = process.env.TECHPULSE_CFT_EXECUTABLE_PATH;
  if (overriddenExecutablePath) {
    await access(overriddenExecutablePath);
    return {
      cacheDir: getChromeForTestingCacheDir(projectRoot),
      requestedBuildId,
      buildId: 'external',
      executablePath: overriddenExecutablePath,
    };
  }

  const cacheDir = getChromeForTestingCacheDir(projectRoot);
  const platform = detectBrowserPlatform();

  if (!platform) {
    throw new Error('Chrome for Testing is not supported on this platform.');
  }

  const resolvedBuildId = await resolveBuildId(Browser.CHROME, platform, requestedBuildId);
  const installedBrowsers = await getInstalledBrowsers({ cacheDir });
  const existingInstall = installedBrowsers.find((installedBrowser) => {
    return (
      installedBrowser.browser === Browser.CHROME &&
      installedBrowser.platform === platform &&
      installedBrowser.buildId === resolvedBuildId
    );
  });

  if (!existingInstall) {
    await install({
      cacheDir,
      browser: Browser.CHROME,
      platform,
      buildId: resolvedBuildId,
      buildIdAlias: requestedBuildId,
      downloadProgressCallback: 'default',
    });
  }

  return {
    cacheDir,
    requestedBuildId,
    buildId: resolvedBuildId,
    executablePath: computeExecutablePath({
      cacheDir,
      browser: Browser.CHROME,
      platform,
      buildId: resolvedBuildId,
    }),
  };
};
