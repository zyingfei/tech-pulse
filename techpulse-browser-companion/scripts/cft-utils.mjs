import fs from 'node:fs/promises';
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
const INSTALL_LOCK_TIMEOUT_MS = 120_000;
const INSTALL_LOCK_POLL_MS = 250;
const INSTALL_LOCK_STALE_MS = 5 * 60_000;
const DEFAULT_LOCK_DIR = '.locks';

export const getChromeForTestingCacheDir = (projectRoot) =>
  path.resolve(projectRoot, '.cache/chrome-for-testing');

const sleep = (ms) => new Promise((resolve) => {
  setTimeout(resolve, ms);
});

const getInstallLockDir = ({ cacheDir, platform, buildId }) =>
  path.join(cacheDir, DEFAULT_LOCK_DIR, `.install-lock-chrome-${platform}-${buildId}`);

const removeStaleLock = async (lockDir) => {
  try {
    const stat = await fs.stat(lockDir);
    if (Date.now() - stat.mtimeMs > INSTALL_LOCK_STALE_MS) {
      await fs.rm(lockDir, { recursive: true, force: true });
    }
  } catch (error) {
    if (error?.code !== 'ENOENT') {
      throw error;
    }
  }
};

export const acquireDirectoryLock = async (lockDir) => {
  const deadline = Date.now() + INSTALL_LOCK_TIMEOUT_MS;
  await fs.mkdir(path.dirname(lockDir), { recursive: true });

  while (true) {
    try {
      await fs.mkdir(lockDir);
      return async () => {
        await fs.rm(lockDir, { recursive: true, force: true });
      };
    } catch (error) {
      if (error?.code !== 'EEXIST') {
        throw error;
      }
      await removeStaleLock(lockDir);
      if (Date.now() >= deadline) {
        throw new Error(`Timed out waiting for lock: ${lockDir}`);
      }
      await sleep(INSTALL_LOCK_POLL_MS);
    }
  }
};

export const acquireProjectLock = async ({ projectRoot, name }) => {
  const lockDir = path.resolve(projectRoot, '.cache', DEFAULT_LOCK_DIR, `${name}.lock`);
  return await acquireDirectoryLock(lockDir);
};

export const ensureChromeForTestingInstalled = async ({
  projectRoot,
  requestedBuildId = DEFAULT_BUILD_ID,
}) => {
  const overriddenExecutablePath = process.env.TECHPULSE_CFT_EXECUTABLE_PATH;
  if (overriddenExecutablePath) {
    await fs.access(overriddenExecutablePath);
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
    const releaseInstallLock = await acquireDirectoryLock(
      getInstallLockDir({ cacheDir, platform, buildId: resolvedBuildId }),
    );

    try {
      const lockedInstalledBrowsers = await getInstalledBrowsers({ cacheDir });
      const lockedExistingInstall = lockedInstalledBrowsers.find((installedBrowser) => {
        return (
          installedBrowser.browser === Browser.CHROME &&
          installedBrowser.platform === platform &&
          installedBrowser.buildId === resolvedBuildId
        );
      });

      if (!lockedExistingInstall) {
        await install({
          cacheDir,
          browser: Browser.CHROME,
          platform,
          buildId: resolvedBuildId,
          buildIdAlias: requestedBuildId,
          downloadProgressCallback: 'default',
        });
      }
    } finally {
      await releaseInstallLock();
    }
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
