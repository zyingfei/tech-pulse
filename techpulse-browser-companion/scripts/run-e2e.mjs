import { spawn } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { acquireProjectLock, ensureChromeForTestingInstalled } from './cft-utils.mjs';

const projectRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

const DEFAULT_STUB_BACKEND_BASE = 'http://127.0.0.1:33080';
const DEFAULT_PAGE_BASE = 'http://127.0.0.1:33173';

const runCommand = (command, args, env) => {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, {
      cwd: projectRoot,
      env,
      stdio: 'inherit',
      shell: process.platform === 'win32',
    });

    child.on('error', reject);
    child.on('exit', (code, signal) => {
      if (code === 0) {
        resolve();
        return;
      }
      reject(
        new Error(
          `${command} ${args.join(' ')} failed with code ${code ?? 'null'} and signal ${signal ?? 'null'}`,
        ),
      );
    });
  });
};

const mode = process.env.TECHPULSE_E2E_MODE === 'alpha' ? 'alpha' : 'stub';
if (mode === 'alpha' && !process.env.TECHPULSE_E2E_BACKEND_BASE) {
  throw new Error('TECHPULSE_E2E_BACKEND_BASE is required for alpha e2e runs');
}
const backendBaseUrl =
  process.env.TECHPULSE_E2E_BACKEND_BASE ??
  DEFAULT_STUB_BACKEND_BASE;
const pageBaseUrl = process.env.TECHPULSE_E2E_PAGE_BASE ?? DEFAULT_PAGE_BASE;
const requestedBuildId = process.env.TECHPULSE_CFT_BUILD_ID ?? 'stable';

const releaseRunLock = await acquireProjectLock({
  projectRoot,
  name: 'browser-companion-e2e',
});

try {
  const chromeForTesting = await ensureChromeForTestingInstalled({
    projectRoot,
    requestedBuildId,
  });

  const extensionHosts =
    process.env.WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS ?? `${backendBaseUrl}/*,${pageBaseUrl}/*`;
  const sharedEnv = {
    ...process.env,
    TECHPULSE_E2E_MODE: mode,
    TECHPULSE_E2E_BACKEND_BASE: backendBaseUrl,
    TECHPULSE_E2E_PAGE_BASE: pageBaseUrl,
    TECHPULSE_CFT_BUILD_ID: chromeForTesting.buildId,
    TECHPULSE_CFT_EXECUTABLE_PATH: chromeForTesting.executablePath,
    WXT_PUBLIC_TECHPULSE_E2E: '1',
    WXT_PUBLIC_TECHPULSE_BACKEND_BASE: backendBaseUrl,
    WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS: extensionHosts,
  };

  console.log(`Building extension for ${mode} mode`);
  console.log(`Backend base: ${backendBaseUrl}`);
  console.log(`Fixture page base: ${pageBaseUrl}`);
  console.log(`Chrome for Testing: ${chromeForTesting.executablePath}`);

  await runCommand('npm', ['run', 'build'], sharedEnv);

  const extensionPath = path.resolve(projectRoot, '.output/chrome-mv3');
  await runCommand(
    'npx',
    ['playwright', 'test', ...process.argv.slice(2)],
    {
      ...sharedEnv,
      TECHPULSE_EXTENSION_PATH: extensionPath,
    },
  );
} finally {
  await releaseRunLock();
}
