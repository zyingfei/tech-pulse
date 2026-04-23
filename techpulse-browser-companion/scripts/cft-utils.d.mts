export function getChromeForTestingCacheDir(projectRoot: string): string;

export function acquireDirectoryLock(lockDir: string): Promise<() => Promise<void>>;

export function acquireProjectLock(options: {
  projectRoot: string;
  name: string;
}): Promise<() => Promise<void>>;

export function ensureChromeForTestingInstalled(options: {
  projectRoot: string;
  requestedBuildId?: string;
}): Promise<{
  cacheDir: string;
  requestedBuildId: string;
  buildId: string;
  executablePath: string;
}>;
